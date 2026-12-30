package top.goldbro.gemini4hyper;

import static org.junit.Assert.assertEquals;

import top.goldbro.gemini4hyper.ModuleConfig.GestureAction;

import org.junit.Test;

public class ModuleConfigTest {

    @Test
    public void fallsBackToTheDefaultForUnknownGestureAction() {
        for (GestureAction def : GestureAction.values()) {
            for (GestureAction action : GestureAction.values()) {
                assertEquals(action, GestureAction.parse(action.name(), def));
            }
            assertEquals(def, GestureAction.parse(null, def));
            assertEquals(def, GestureAction.parse("REMOVED_OPTION", def));
        }
    }
}
