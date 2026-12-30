package top.goldbro.gitea.gemini4hyper;

import static org.junit.Assert.assertEquals;

import top.goldbro.gitea.gemini4hyper.ModuleConfig.NavigationBarAction;

import org.junit.Test;

public class ModuleConfigTest {

    @Test
    public void fallsBackToGeminiForUnknownNavigationBarAction() {
        for (NavigationBarAction action : NavigationBarAction.values()) {
            assertEquals(action, NavigationBarAction.parse(action.name()));
        }
        assertEquals(NavigationBarAction.GEMINI, NavigationBarAction.parse(null));
        assertEquals(NavigationBarAction.GEMINI, NavigationBarAction.parse("REMOVED_OPTION"));
    }
}
