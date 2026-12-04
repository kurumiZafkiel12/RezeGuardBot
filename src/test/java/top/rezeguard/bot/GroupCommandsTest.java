package top.rezeguard.bot;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeAllChatAdministrators;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeAllPrivateChats;
import org.telegram.telegrambots.meta.bots.AbsSender;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GroupCommandsTest {
    @Test
    void registersValidCommandNamesInEachTelegramScope() throws Exception {
        AbsSender sender = mock(AbsSender.class);
        new GroupCommands().setGroupCommands(sender);

        ArgumentCaptor<SetMyCommands> methods = ArgumentCaptor.forClass(SetMyCommands.class);
        verify(sender, times(2)).execute(methods.capture());
        List<SetMyCommands> registrations = methods.getAllValues();
        assertInstanceOf(BotCommandScopeAllChatAdministrators.class, registrations.get(0).getScope());
        assertInstanceOf(BotCommandScopeAllPrivateChats.class, registrations.get(1).getScope());
        assertTrue(registrations.stream().flatMap(method -> method.getCommands().stream())
                .allMatch(command -> command.getCommand().matches("[a-z0-9_]{1,32}")));
        assertFalse(names(registrations.get(0)).contains("rank"));
        assertTrue(names(registrations.get(0)).contains("warnretry"));
        assertTrue(names(registrations.get(1)).containsAll(List.of("joinrequests", "reviewcases", "mycases", "appeal")));
    }

    private List<String> names(SetMyCommands method) {
        return method.getCommands().stream().map(BotCommand::getCommand).collect(Collectors.toList());
    }
}
