package com.green.keyboard_project.repository;

import com.green.keyboard_project.entity.Address;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AddressRepository extends JpaRepository<Address, Integer> {
    Optional<Address> findByUser_UserIdAndIsDefaultTrue(int userId);

    // 기본 배송지를 최상단에 두고 나머지 배송지를 등록순으로 조회
    List<Address> findByUser_UserIdOrderByIsDefaultDescAddressIdAsc(int userId);
}
