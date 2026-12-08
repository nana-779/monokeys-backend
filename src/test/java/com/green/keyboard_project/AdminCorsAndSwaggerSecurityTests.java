package com.green.keyboard_project;

import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "cors.allowed-origin=https://monokeys.shop")
class AdminCorsAndSwaggerSecurityTests {

    @Autowired WebApplicationContext context;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired AuthCookieFactory cookieFactory;

    private MockMvc mvc;
    private Cookie userCookie;
    private Cookie adminCookie;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();

        String userToken = jwtTokenProvider.createAccessToken(1001, User.RoleType.USER);
        userCookie = new Cookie(cookieFactory.accessCookie(userToken).getName(), userToken);

        String adminToken = jwtTokenProvider.createAccessToken(1002, User.RoleType.ADMIN);
        adminCookie = new Cookie(cookieFactory.accessCookie(adminToken).getName(), adminToken);
    }

    @Test
    void restrictsSwaggerEndpointsToAdminByDefault() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isUnauthorized());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isUnauthorized());

        mvc.perform(get("/v3/api-docs").cookie(userCookie)).andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs.yaml").cookie(userCookie)).andExpect(status().isForbidden());
        mvc.perform(get("/swagger-ui/index.html").cookie(userCookie)).andExpect(status().isForbidden());

        mvc.perform(get("/v3/api-docs").cookie(adminCookie)).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs.yaml").cookie(adminCookie)).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/index.html").cookie(adminCookie)).andExpect(status().isOk());
    }

    @Test
    void adminProductsFollowsConfiguredCorsOriginWithoutHardcodedLocalhost() throws Exception {
        mvc.perform(options("/api/admin/products")
                        .header(HttpHeaders.ORIGIN, "https://monokeys.shop")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://monokeys.shop"));

        mvc.perform(options("/api/admin/products")
                        .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());
    }
}
