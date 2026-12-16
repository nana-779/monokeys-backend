package com.green.keyboard_project;

import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.RefreshTokenRepository;
import com.green.keyboard_project.service.email.ResendEmailService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Full cookie authentication and withdrawal against the isolated in-memory test database. */
@SpringBootTest
@Transactional
class AuthCookieIntegrationTests {
 @Autowired WebApplicationContext context;
 @Autowired UserRepository users;
 @Autowired RefreshTokenRepository tokens;
 @MockitoBean ResendEmailService mail;
 MockMvc mvc;
 @BeforeEach void setup(){
  mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf()).build();
  given(mail.isConfigured()).willReturn(true);
 }
 void signup(String email) throws Exception {
  String verificationToken = issueSignupToken(email);
  mvc.perform(post("/api/users/signup").contentType("application/json").content("""
   {"email":"%s","password":"Keyboard123","name":"테스트 회원","phoneNumber":"01012345678",
    "verificationToken":"%s",
    "defaultAddress":{"zonecode":"04524","roadAddress":"서울 세종대로","detailAddress":"101호"},
    "termsConsent":{"serviceTerms":true,"privacyPolicy":true}}
   """.formatted(email, verificationToken))).andExpect(status().isCreated());
 }
 private String issueSignupToken(String email) throws Exception {
  var code = new AtomicReference<String>();
  given(mail.sendVerificationCode(eq(email), anyString())).willAnswer(call -> {
   code.set(call.getArgument(1));
   return "mock-delivery";
  });
  var mapper = JsonMapper.builder().build();
  var sent = mvc.perform(post("/api/auth/email/send").contentType("application/json")
          .content("{\"email\":\"%s\"}".formatted(email)))
   .andExpect(status().isOk()).andReturn();
  String challenge = mapper.readTree(sent.getResponse().getContentAsString())
          .path("data").path("challengeId").stringValue();
  var verified = mvc.perform(post("/api/auth/email/verify").contentType("application/json")
          .content("{\"email\":\"%s\",\"challengeId\":\"%s\",\"code\":\"%s\"}"
                  .formatted(email, challenge, code.get())))
   .andExpect(status().isOk()).andReturn();
  return mapper.readTree(verified.getResponse().getContentAsString())
          .path("data").path("verificationToken").stringValue();
 }
 Cookie[] login(String email)throws Exception{
  var res=mvc.perform(post("/api/auth/login").contentType("application/json").content("{\"email\":\""+email+"\",\"password\":\"Keyboard123\"}"))
   .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true)).andReturn().getResponse();
  var headers=res.getHeaders("Set-Cookie");assertThat(headers).hasSize(2).allMatch(v->v.contains("HttpOnly")&&v.contains("SameSite=Lax"));
  return headers.stream().map(v->{var pair=v.split(";",2)[0].split("=",2);return new Cookie(pair[0],pair[1]);}).toArray(Cookie[]::new);
 }
 @Test void signupLoginRefreshWithdrawalAndCookieExpiry()throws Exception{
  String email="auth-flow@example.com";signup(email);var cookies=login(email);
  int userId=users.findByEmail(email).orElseThrow().getUserId();
  mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isOk()).andExpect(jsonPath("$.data.user.email").value(email));
  mvc.perform(post("/api/auth/refresh").cookie(cookies)).andExpect(status().isNoContent());
  mvc.perform(post("/api/users/me/verify-password").cookie(cookies).contentType("application/json").content("{\"password\":\"Keyboard123\"}"))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(true));
  var response=mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json").content("{\"password\":\"Keyboard123\"}"))
   .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true)).andReturn().getResponse();
  assertThat(response.getHeaders("Set-Cookie")).hasSize(2).allMatch(v->v.contains("Max-Age=0")&&v.contains("HttpOnly")&&v.contains("SameSite=Lax")&&v.contains("Path=/"));
  assertThat(users.findByEmail(email)).isEmpty();assertThat(tokens.count()).isZero();
  var withdrawn=users.findById(userId).orElseThrow();
  assertThat(withdrawn.isDeleted()).isTrue();
  assertThat(withdrawn.getDeletedAt()).isNotNull();
  assertThat(withdrawn.getEmail()).hasSize(50).endsWith("@account.invalid");
  assertThat(withdrawn.getName()).isEqualTo("탈퇴 회원");
  assertThat(withdrawn.getPhoneNumber()).isNull();
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\""+email+"\",\"password\":\"Keyboard123\"}"))
    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.success").value(false));
  mvc.perform(post("/api/auth/refresh").cookie(cookies)).andExpect(status().isUnauthorized());
  mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isUnauthorized());
 }
 @Test void wrongPasswordPreservesAccountTokensAndOtherMember() throws Exception {
  String email="withdraw-wrong@example.com";signup(email);var cookies=login(email);
  signup("withdraw-other@example.com");var otherCookies=login("withdraw-other@example.com");
  int id=users.findByEmail(email).orElseThrow().getUserId();
  long count=tokens.count();
  mvc.perform(post("/api/users/me/verify-password").cookie(cookies).contentType("application/json")
    .content("{\"password\":\"Wrong123\"}"))
    .andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false));
  var failure=mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json")
    .content("{\"password\":\"Wrong123\"}"))
    .andExpect(status().isForbidden()).andExpect(jsonPath("$.success").value(false)).andReturn().getResponse();
  assertThat(failure.getHeaders("Set-Cookie")).isEmpty();
  assertThat(users.findById(id).orElseThrow().isDeleted()).isFalse();
  assertThat(users.findById(id).orElseThrow().getEmail()).isEqualTo(email);
  assertThat(tokens.count()).isEqualTo(count);
  mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json")
    .content("{\"password\":\"Keyboard123\"}"))
    .andExpect(status().isOk());
  assertThat(tokens.count()).isEqualTo(count-1);
  assertThat(users.findByEmail("withdraw-other@example.com").orElseThrow().isDeleted()).isFalse();
  mvc.perform(post("/api/auth/refresh").cookie(otherCookies)).andExpect(status().isNoContent());
  mvc.perform(get("/api/auth/me").cookie(otherCookies)).andExpect(status().isOk());
 }
 @Test void forgedAccessCookieCannotVerifyOrWithdraw() throws Exception {
  signup("forged-member@example.com");
  for (var request : java.util.List.of(post("/api/users/me/verify-password"),delete("/api/users/me"))) {
   mvc.perform(request.cookie(new Cookie("access_token","invalid.jwt.value")).contentType("application/json")
     .content("{\"password\":\"Keyboard123\"}"))
     .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.success").value(false));
  }
  assertThat(users.findByEmail("forged-member@example.com").orElseThrow().isDeleted()).isFalse();
 }
 @Test void logoutRevokesRefreshAndAnonymousCannotWithdraw()throws Exception{
  signup("logout@example.com");var cookies=login("logout@example.com");
  mvc.perform(post("/api/auth/logout").cookie(cookies)).andExpect(status().isNoContent());
  assertThat(tokens.count()).isZero();
  mvc.perform(post("/api/auth/refresh").cookie(cookies)).andExpect(status().isUnauthorized());
  mvc.perform(delete("/api/users/me").contentType("application/json").content("{\"password\":\"Keyboard123\"}"))
   .andExpect(status().isUnauthorized());
 }
 @Test void fiveFailedLoginsLockEvenCorrectPasswordWith429()throws Exception{
  String email="lockout@example.com";signup(email);
  String wrong="{\"email\":\""+email+"\",\"password\":\"Wrong1234\"}";
  for(int i=0;i<5;i++){
   mvc.perform(post("/api/auth/login").contentType("application/json").content(wrong))
    .andExpect(status().isUnauthorized());
  }
  // 5번 틀린 뒤에는 맞는 비밀번호여도 잠겨서 429
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\""+email+"\",\"password\":\"Keyboard123\"}"))
   .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.success").value(false))
   .andExpect(jsonPath("$.message").value(com.green.keyboard_project.service.LoginAttemptService.LOCKED_MESSAGE));
  // 가입 안 된 이메일도 똑같이 잠김 (잠금 여부로 가입 여부를 알 수 없게)
  String unknown="{\"email\":\"nobody-lock@example.com\",\"password\":\"Wrong1234\"}";
  for(int i=0;i<5;i++){
   mvc.perform(post("/api/auth/login").contentType("application/json").content(unknown)).andExpect(status().isUnauthorized());
  }
  mvc.perform(post("/api/auth/login").contentType("application/json").content(unknown)).andExpect(status().isTooManyRequests());
 }
 // BCrypt 한도(72바이트)를 넘는 비밀번호는 서비스에 들어가기 전에 400으로 거절 (500 방지)
 @Test void rejectsLoginPasswordOver72BytesWith400()throws Exception{
  String email="long-password@example.com";signup(email);
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\""+email+"\",\"password\":\""+"a".repeat(73)+"\"}"))
   .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
   // @AssertTrue 메서드 이름(passwordLengthValid)이 응답에 붙지 않고 미리 정한 문구만 와야 함
   .andExpect(jsonPath("$.message").value("비밀번호 길이를 확인해 주세요.\n"));
 }
 // 깨진 JSON 로그인 요청은 서버 오류(500)가 아니라 요청 오류(400)로 처리
 @Test void rejectsMalformedLoginJsonWith400()throws Exception{
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\"broken@example.com\",\"password\":\"Wrong1234\""))
   .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
   .andExpect(jsonPath("$.message").value("요청 형식을 확인해 주세요."));
 }
 // 72바이트까지는 길이 검사를 통과해 일반 로그인 실패(401)로 처리
 @Test void acceptsLoginPasswordOf72BytesForAuthentication()throws Exception{
  String email="boundary-password@example.com";signup(email);
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\""+email+"\",\"password\":\""+"a".repeat(72)+"\"}"))
   .andExpect(status().isUnauthorized());
 }
 // 한글은 글자당 3바이트라 25자(75바이트)도 400으로 거절
 @Test void rejectsLoginKoreanPasswordOver72BytesWith400()throws Exception{
  String email="korean-password@example.com";signup(email);
  mvc.perform(post("/api/auth/login").contentType("application/json")
    .content("{\"email\":\""+email+"\",\"password\":\""+"가".repeat(25)+"\"}"))
   .andExpect(status().isBadRequest());
 }
 @Test void refreshRotatesRefreshTokenAndRejectsOldOne()throws Exception{
  String email="rotation@example.com";signup(email);var cookies=login(email);
  long count=tokens.count();
  var res=mvc.perform(post("/api/auth/refresh").cookie(cookies)).andExpect(status().isNoContent()).andReturn().getResponse();
  // 재발급 응답에 Access·Refresh 쿠키가 모두 새로 내려와야 함
  var headers=res.getHeaders("Set-Cookie");
  assertThat(headers).hasSize(2).anyMatch(v->v.startsWith("access_token=")).anyMatch(v->v.startsWith("refresh_token="));
  var newCookies=headers.stream().map(v->{var pair=v.split(";",2)[0].split("=",2);return new Cookie(pair[0],pair[1]);}).toArray(Cookie[]::new);
  // 회원당 1개 유지: 행이 늘지 않고 해시만 교체됨
  assertThat(tokens.count()).isEqualTo(count);
  // 이전 Refresh Token은 더 이상 쓸 수 없음
  mvc.perform(post("/api/auth/refresh").cookie(cookies)).andExpect(status().isUnauthorized());
  // 새 Refresh Token으로는 다시 재발급 가능
  mvc.perform(post("/api/auth/refresh").cookie(newCookies)).andExpect(status().isNoContent());
 }
 @Test void rotateSucceedsOnlyOnceForSameOldToken()throws Exception{
  // 같은 옛 토큰으로 교체를 두 번 시도하면 첫 번째만 성공 (동시 재발급 시 하나만 성공하는 것과 같은 상황)
  String email="rotate-once@example.com";signup(email);var cookies=login(email);
  String refresh=java.util.Arrays.stream(cookies).filter(c->c.getName().equals("refresh_token")).findFirst().orElseThrow().getValue();
  String oldHash=com.green.keyboard_project.security.TokenHasher.sha256(refresh);
  var expiresAt=java.time.LocalDateTime.now().plusDays(7);
  assertThat(tokens.rotate(oldHash,"a".repeat(64),expiresAt)).isEqualTo(1);
  assertThat(tokens.rotate(oldHash,"b".repeat(64),expiresAt)).isZero();
 }
 @Test void signupIsRejectedWhenAlreadyLoggedIn()throws Exception{
  // 로그인한 상태로 가입 API를 부르면 컨트롤러에 가기 전에 보안 설정에서 403으로 막혀야 함
  String email="logged-in@example.com";signup(email);var cookies=login(email);
  String newEmail="second-account@example.com";
  String token=issueSignupToken(newEmail);
  mvc.perform(post("/api/users/signup").cookie(cookies).contentType("application/json").content(signupBody(newEmail,token)))
   .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("접근 권한이 없습니다."));
  // 인증 토큰이 유효해도 새 계정은 만들어지지 않아야 함
  assertThat(users.findByEmail(newEmail)).isEmpty();
 }
 @Test void signupIgnoresInvalidAccessTokenCookie()throws Exception{
  // 위조·만료된 Access Token 쿠키는 로그인으로 보지 않으므로 가입이 정상 진행되어야 함
  String email="invalid-cookie@example.com";
  String token=issueSignupToken(email);
  mvc.perform(post("/api/users/signup").cookie(new Cookie("access_token","invalid.token.value"))
    .contentType("application/json").content(signupBody(email,token)))
   .andExpect(status().isCreated());
 }
 private String signupBody(String email,String verificationToken){
  return """
   {"email":"%s","password":"Keyboard123","name":"테스트 회원","phoneNumber":"01012345678",
    "verificationToken":"%s",
    "defaultAddress":{"zonecode":"04524","roadAddress":"서울 세종대로","detailAddress":"101호"},
    "termsConsent":{"serviceTerms":true,"privacyPolicy":true}}
   """.formatted(email, verificationToken);
 }
}
