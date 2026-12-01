package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.address.AddressResponse;
import com.green.keyboard_project.dto.address.AddressSaveRequest;
import com.green.keyboard_project.entity.Address;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.AddressRepository;
import com.green.keyboard_project.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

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

    /** 신규 배송지를 등록합니다. 첫 배송지이거나 기본 설정 선택 시 기존 기본 배송지를 해제합니다. */
    @Transactional
    public AddressResponse createAddress(int userId, AddressSaveRequest request) {
        User user = findActiveUser(userId);
        List<Address> existingAddresses = addressRepository.findByUser_UserIdOrderByIsDefaultDescAddressIdAsc(userId);
        if (existingAddresses.size() >= MAX_ADDRESSES_PER_USER) {
            throw new InvalidStateException("배송지는 최대 " + MAX_ADDRESSES_PER_USER + "개까지 등록할 수 있습니다.");
        }
        validateNoDuplicates(existingAddresses, request, null);

        LocalDateTime now = LocalDateTime.now();
        boolean makeDefault = existingAddresses.isEmpty() || Boolean.TRUE.equals(request.isDefault());
        if (makeDefault) {
            clearDefaultIn(existingAddresses, now);
        }

        Address saved = addressRepository.save(buildAddress(user, request, makeDefault, now));
        return AddressResponse.from(saved);
    }

    /** 기존 배송지 정보를 수정합니다. (중복 주소 검사 및 기본 배송지 전환 포함) */
    @Transactional
    public AddressResponse updateAddress(int userId, int addressId, AddressSaveRequest request) {
        findActiveUser(userId);
        List<Address> existingAddresses = addressRepository.findByUser_UserIdOrderByIsDefaultDescAddressIdAsc(userId);
        Address address = findOwnedAddressIn(existingAddresses, addressId);
        validateNoDuplicates(existingAddresses, request, addressId);

        LocalDateTime now = LocalDateTime.now();
        if (Boolean.TRUE.equals(request.isDefault()) && !address.isDefault()) {
            clearDefaultIn(existingAddresses, now);
            address.setDefault(true);
        }

        applyAddressDetails(address, request, now);
        return AddressResponse.from(addressRepository.save(address));
    }

    /** 특정 배송지를 기본 배송지로 전환합니다. */
    @Transactional
    public AddressResponse setDefaultAddress(int userId, int addressId) {
        findActiveUser(userId);
        Address address = addressRepository.findByAddressIdAndUser_UserId(addressId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("배송지를 찾을 수 없습니다."));
        if (!address.isDefault()) {
            LocalDateTime now = LocalDateTime.now();
            addressRepository.findByUser_UserIdAndIsDefaultTrue(userId)
                    .ifPresent(current -> {
                        current.setDefault(false);
                        current.setUpdatedAt(now);
                    });
            address.setDefault(true);
            address.setUpdatedAt(now);
            addressRepository.save(address);
        }
        return AddressResponse.from(address);
    }

    /** 배송지를 삭제합니다. 최소 1개는 유지하며, 기본 배송지 삭제 시 최근 배송지를 기본으로 승계합니다. */
    @Transactional
    public void deleteAddress(int userId, int addressId) {
        findActiveUser(userId);
        List<Address> existingAddresses = addressRepository.findByUser_UserIdOrderByIsDefaultDescAddressIdAsc(userId);
        Address address = findOwnedAddressIn(existingAddresses, addressId);

        if (existingAddresses.size() <= 1) {
            throw new InvalidStateException("최소 1개의 배송지는 유지되어야 합니다.");
        }

        boolean wasDefault = address.isDefault();
        addressRepository.delete(address);

        if (wasDefault) {
            LocalDateTime now = LocalDateTime.now();
            existingAddresses.stream()
                    .filter(candidate -> candidate.getAddressId() != addressId)
                    .max(Comparator.comparing(Address::getUpdatedAt).thenComparingInt(Address::getAddressId))
                    .ifPresent(nextDefault -> {
                        nextDefault.setDefault(true);
                        nextDefault.setUpdatedAt(now);
                        addressRepository.save(nextDefault);
                    });
        }
    }

    private User findActiveUser(int userId) {
        return userRepository.findById(userId)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("회원 정보를 찾을 수 없습니다."));
    }

    private Address findOwnedAddressIn(List<Address> existingAddresses, int addressId) {
        return existingAddresses.stream()
                .filter(item -> item.getAddressId() == addressId)
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("배송지를 찾을 수 없습니다."));
    }

    private void clearDefaultIn(List<Address> existingAddresses, LocalDateTime now) {
        for (Address item : existingAddresses) {
            if (item.isDefault()) {
                item.setDefault(false);
                item.setUpdatedAt(now);
            }
        }
    }

    private Address buildAddress(User user, AddressSaveRequest request, boolean isDefault, LocalDateTime now) {
        Address address = new Address();
        address.setUser(user);
        address.setDefault(isDefault);
        address.setCreatedAt(now);
        applyAddressDetails(address, request, now);
        return address;
    }

    private void applyAddressDetails(Address address, AddressSaveRequest request, LocalDateTime now) {
        address.setAddressAlias(request.addressAlias().trim());
        address.setRecipientName(request.recipientName().trim());
        address.setRecipientPhone(request.recipientPhone().trim());
        address.setPostalCode(request.postalCode().trim());
        address.setRoadAddress(request.roadAddress().trim());
        address.setDetailAddress(request.detailAddress().trim());
        address.setUpdatedAt(now);
    }

    private void validateNoDuplicates(
            List<Address> existingAddresses,
            AddressSaveRequest request,
            Integer excludeAddressId
    ) {
        List<Address> others = existingAddresses.stream()
                .filter(existing -> excludeAddressId == null || existing.getAddressId() != excludeAddressId)
                .toList();

        if (others.stream().anyMatch(existing -> hasSameAlias(existing, request))) {
            throw new InvalidStateException("이미 사용 중인 배송지 별칭입니다.");
        }
        if (others.stream().anyMatch(existing -> hasSameDestination(existing, request))) {
            throw new InvalidStateException("동일한 수령인 및 주소의 배송지가 이미 등록되어 있습니다.");
        }
    }

    private boolean hasSameAlias(Address existing, AddressSaveRequest request) {
        return existing.getAddressAlias() != null
                && existing.getAddressAlias().equalsIgnoreCase(request.addressAlias().trim());
    }

    private boolean hasSameDestination(Address existing, AddressSaveRequest request) {
        return Objects.equals(existing.getRecipientName(), request.recipientName().trim())
                && Objects.equals(existing.getRecipientPhone(), request.recipientPhone().trim())
                && Objects.equals(existing.getPostalCode(), request.postalCode().trim())
                && Objects.equals(existing.getRoadAddress(), request.roadAddress().trim())
                && Objects.equals(existing.getDetailAddress(), request.detailAddress().trim());
    }
}
