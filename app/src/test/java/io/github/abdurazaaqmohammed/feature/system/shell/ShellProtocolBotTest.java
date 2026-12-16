package io.github.abdurazaaqmohammed.feature.system.shell;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ShellProtocolBotTest {
    @Test
    public void followingBotLogsUsesThePty() {
        assertTrue(ShellProtocol.requiresInteractive("bot logs meubot -f"));
        assertTrue(ShellProtocol.requiresInteractive("bot logs meubot -n 50 --follow"));
        assertTrue(ShellProtocol.requiresInteractive("bot log meubot -f -n 5"));
        assertTrue(ShellProtocol.requiresInteractive("cd /root/bot && bot logs meubot -f"));
    }

    @Test
    public void shortBotCommandsStayNonInteractive() {
        assertFalse(ShellProtocol.requiresInteractive("bot logs meubot"));
        assertFalse(ShellProtocol.requiresInteractive("bot list"));
        assertFalse(ShellProtocol.requiresInteractive("bot start meubot"));
        assertFalse(ShellProtocol.requiresInteractive("bot stop meubot"));
    }
}
