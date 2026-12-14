package com.mogakjak.mogakjak.domain.user.service;

import com.mogakjak.mogakjak.domain.chat.realtime.ChatLifecycleEvents;
import com.mogakjak.mogakjak.domain.user.entity.User;
import com.mogakjak.mogakjak.domain.user.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserChatWithdrawalTest {
    @Test void softAccountDeletionAnnouncesChatDisplayAndAccessChange() {
        UUID id = UUID.randomUUID(); var user = User.create("test@example.com", "name");
        var repository = mock(UserRepository.class); var publisher = mock(ApplicationEventPublisher.class);
        when(repository.findById(id)).thenReturn(Optional.of(user));
        new UserService(repository, mock(UserProviderRepository.class), publisher).deleteUser(id);
        assertTrue(user.getIsDeleted()); verify(publisher).publishEvent(new ChatLifecycleEvents.AccountDeleted(id));
        verify(repository, never()).delete(user);
    }
}
