package com.mogakjak.mogakjak.domain.user.service;

import com.mogakjak.mogakjak.domain.user.controller.dto.AgreementRequest;
import com.mogakjak.mogakjak.domain.user.controller.dto.MemberListResDto;
import com.mogakjak.mogakjak.domain.user.controller.dto.UserSearchResponse;
import com.mogakjak.mogakjak.domain.user.entity.User;
import com.mogakjak.mogakjak.domain.user.entity.UserProvider;
import com.mogakjak.mogakjak.domain.user.repository.UserProviderRepository;
import com.mogakjak.mogakjak.domain.user.repository.UserRepository;
import com.mogakjak.mogakjak.global.enumerate.ProviderType;
import com.mogakjak.mogakjak.global.exception.CustomException;
import com.mogakjak.mogakjak.global.exception.status.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import com.mogakjak.mogakjak.domain.chat.realtime.ChatLifecycleEvents;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

    private final UserRepository userRepository;
    private final UserProviderRepository userProviderRepository;
    private final ApplicationEventPublisher chatEvents;

    @Transactional
    public User createUser(String email, String name) {
        User user = User.create(email, name);

        return userRepository.save(user);
    }

    @Transactional
    public UserProvider createUserProvider(User user, ProviderType providerType, String providerId) {
        UserProvider userProvider = UserProvider.builder()
                .user(user)
                .type(providerType)
                .providerId(providerId)
                .build();

        return userProviderRepository.save(userProvider);
    }

    @Transactional
    public List<UserSearchResponse> searchUsers(String nickname) {
        if (nickname.isBlank()) {
            return List.of();
        }

        return userRepository.findByNameContaining(nickname).stream()
                .map(UserSearchResponse::from)
                .collect(Collectors.toList());
    }

    public List<MemberListResDto> findAll() {
        List<User> members = userRepository.findAll();
        List<MemberListResDto> memberListResDtos = new ArrayList<>();
        for (User m : members) {
            MemberListResDto memberListResDto = new MemberListResDto();
            memberListResDto.setId(m.getId());
            memberListResDto.setEmail(m.getEmail());
            memberListResDto.setImageUrl(m.getImageUrl());
            memberListResDto.setName(m.getName());
            memberListResDtos.add(memberListResDto);
        }
        return memberListResDtos;
    }

    @Transactional
    public boolean checkFirstVisitAndMarkOnboarded(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND));

        // 온보딩을 이미 했다면 false 반환 (첫 방문 아님)
        if (user.getIsOnboard()) {
            return false;
        }

        // 온보딩 안 되어 있으면 isOnboard true로 변경하고 true 반환 (첫 방문 맞음)
        user.updateIsOnboard(true);
        return true;
    }

    @Transactional
    public void deleteUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND));

        user.softDelete();
        chatEvents.publishEvent(new ChatLifecycleEvents.AccountDeleted(userId));
    }

    @Transactional
    public void agreeTerms(UUID userId, AgreementRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND));

        if (!Boolean.TRUE.equals(request.isTermsAgreed())
                || !Boolean.TRUE.equals(request.isPrivacyAgreed())) {
            throw new CustomException(ErrorCode.REQUIRED_AGREEMENT_MISSING);
        }

        user.agreeTerms();
        user.agreePrivacy();

        if (Boolean.TRUE.equals(request.isMarketingAgreed())){
            user.agreeMarketing();
        }
    }
}
