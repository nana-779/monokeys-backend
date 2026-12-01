package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.address.AddressResponse;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.AddressRepository;
import com.green.keyboard_project.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 회원 배송지 목록 조회·추가·수정·삭제·기본 배송지 변경을 처리합니다.
 */
@Service
@RequiredArgsConstructor
public class AddressService {

    private static final int MAX_ADDRESSES_PER_USER = 10;

    private final AddressRepository addressRepository;
    private final UserRepository userRepository;

    /** 회원의 저장된 배송지 목록을 기본 배송지 우선으로 조회합니다. */
    @Transactional(readOnly = true)
    public List<AddressResponse> getMyAddresses(int userId) {
        findActiveUser(userId);
        return addressRepository.findByUser_UserIdOrderByIsDefaultDescAddressIdAsc(userId)
                .stream()
                .map(AddressResponse::from)
                .toList();
    }

    private User findActiveUser(int userId) {
        return userRepository.findById(userId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("회원 정보를 찾을 수 없습니다."));
    }
}
