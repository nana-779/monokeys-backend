package com.green.keyboard_project.repository;

import com.green.keyboard_project.entity.SocialAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

// 메서드 이름 규칙(findBy, existsBy, deleteBy + 필드명)대로 지으면 스프링이 SQL을 자동으로 만들어 줌
// 예: findByProviderAndProviderUserId → WHERE provider = ? AND provider_user_id = ?
//     User_UserId → 연결된 user의 user_id
@Repository
public interface SocialAccountRepository extends JpaRepository<SocialAccount, Integer> {

    // 카카오 로그인: 이 카카오 회원번호와 연결된 회원 찾기
    Optional<SocialAccount> findByProviderAndProviderUserId(SocialAccount.Provider provider, String providerUserId);

    // 탈퇴 시 연결 끊기: 회원의 카카오 회원번호 꺼내기
    Optional<SocialAccount> findByUser_UserIdAndProvider(int userId, SocialAccount.Provider provider);

    // 소셜 회원인지 확인 (비밀번호 메뉴 숨김, 탈퇴 방식 구분)
    boolean existsByUser_UserId(int userId);

    // 탈퇴 시 연결 정보 삭제 (Soft Delete라 DB의 CASCADE가 동작하지 않음)
    void deleteByUser_UserId(int userId);
}
