package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.wishlist.WishlistPageResponse;
import com.green.keyboard_project.dto.wishlist.WishlistProductsResponse;
import com.green.keyboard_project.dto.wishlist.WishlistStatusResponse;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.service.WishlistService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/wishlist")
public class WishlistController {
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_BATCH_SIZE = 100;

    private final WishlistService wishlists;

    // 같은 GET 경로에서 페이지 목록과 상품 ID 일괄 확인을 구분한다.
    @GetMapping(params = "!productIds")
    public ApiResponse<WishlistPageResponse> getItems(
            @AuthenticationPrincipal Integer userId,
            @RequestParam MultiValueMap<String, String> parameters
    ) {
        int memberId = requireUserId(userId);
        int page = readPageParameter(parameters, "page", 0, 0, Integer.MAX_VALUE);
        int size = readPageParameter(parameters, "size", DEFAULT_PAGE_SIZE, 1, MAX_PAGE_SIZE);
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new InvalidStateException("페이지 조회 범위를 초과했습니다.");
        }
        return ApiResponse.ok(wishlists.getItems(memberId, page, size));
    }

    @GetMapping(params = "productIds")
    public ApiResponse<WishlistProductsResponse> getStatuses(
            @AuthenticationPrincipal Integer userId,
            @RequestParam MultiValueMap<String, String> parameters
    ) {
        int memberId = requireUserId(userId);
        if (parameters.containsKey("page") || parameters.containsKey("size")) {
            throw new InvalidStateException("일괄 상태 조회에 page 또는 size를 사용할 수 없습니다.");
        }
        String[] ids = singleValue(parameters, "productIds").split(",", MAX_BATCH_SIZE + 1);
        if (ids.length > MAX_BATCH_SIZE) {
            throw new InvalidStateException("상품 ID는 최대 " + MAX_BATCH_SIZE + "개까지 조회할 수 있습니다.");
        }
        List<Integer> productIds = Arrays.stream(ids).map(String::trim)
                .map(WishlistController::parseProductId).distinct().toList();
        return ApiResponse.ok(wishlists.getStatuses(memberId, productIds));
    }

    // 등록과 해제를 분리해 같은 요청이 다시 와도 찜 상태가 반전되지 않게 한다.
    @PutMapping("/{productId}")
    public ApiResponse<WishlistStatusResponse> add(@AuthenticationPrincipal Integer userId,
                                                  @PathVariable("productId") String productId) {
        return ApiResponse.ok(wishlists.add(requireUserId(userId), parseProductId(productId)));
    }

    @DeleteMapping("/{productId}")
    public ApiResponse<WishlistStatusResponse> remove(@AuthenticationPrincipal Integer userId,
                                                     @PathVariable("productId") String productId) {
        return ApiResponse.ok(wishlists.remove(requireUserId(userId), parseProductId(productId)));
    }

    // 요청 값으로 회원 ID를 받지 않고 인증 필터가 설정한 본인 ID만 사용한다.
    private static int requireUserId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인이 필요합니다.");
        }
        return userId;
    }

    private static int readPageParameter(MultiValueMap<String, String> parameters, String name,
                                         int defaultValue, int min, int max) {
        return parameters.containsKey(name)
                ? parseInt(singleValue(parameters, name), min, max, "유효하지 않은 " + name + " 값입니다.")
                : defaultValue;
    }

    private static String singleValue(MultiValueMap<String, String> parameters, String name) {
        List<String> values = parameters.get(name);
        if (values == null || values.size() != 1) {
            throw new InvalidStateException(name + " 값은 하나만 지정해야 합니다.");
        }
        return values.getFirst();
    }

    private static int parseProductId(String value) {
        return parseInt(value, 1, Integer.MAX_VALUE, "상품 ID는 양의 정수여야 합니다.");
    }

    private static int parseInt(String value, int min, int max, String errorMessage) {
        int number;
        try {
            number = Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new InvalidStateException(errorMessage);
        }
        if (number < min || number > max) {
            throw new InvalidStateException(errorMessage);
        }
        return number;
    }
}
