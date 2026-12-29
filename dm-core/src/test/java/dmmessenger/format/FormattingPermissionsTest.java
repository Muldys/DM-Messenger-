package dmmessenger.format;

import org.junit.jupiter.api.Test;
import java.util.Set;
import static dmmessenger.format.FormattingPermissions.*;
import static org.junit.jupiter.api.Assertions.*;

class FormattingPermissionsTest {
    private static final String GRADIENT = "<gradient:#680CC3:#D200FF>Hello ☺</gradient>";

    @Test void plainTextEmojiAndUnrecognizedSyntaxNeedNoFormattingRights() {
        for (Scope scope : Scope.values()) {
            assertNull(missing("Hello ☺ & fish &#NOPE <unknown>ok</unknown>", scope, node -> false));
            assertNull(missing(null, scope, node -> false));
        }
    }

    @Test void solidColorsAndGradientsAreIndependentForEveryScope() {
        for (Scope scope : Scope.values()) {
            Set<String> onlyColor = Set.of(scope.permission("color"));
            Set<String> onlyGradient = Set.of(scope.permission("gradient"));
            for (String text : new String[]{"&aGreen", "&FWhite", "&#680CC3Purple"}) {
                assertNull(missing(text, scope, onlyColor::contains));
                assertEquals(scope.permission("color"), missing(text, scope, onlyGradient::contains));
            }
            assertNull(missing(GRADIENT, scope, onlyGradient::contains));
            assertEquals(scope.permission("gradient"), missing(GRADIENT, scope, onlyColor::contains));
        }
        assertEquals("Hello ☺", TextFormatter.parseLegacy(GRADIENT, false, false, false, true).plainText());
    }

    @Test void messageHexGrantDoesNotEnableLegacyGradientOrOtherScopes() {
        var hexOnly = Set.of("dmmessenger.format.hex");
        assertNull(missing("&#680CC3Hello", Scope.MESSAGE, hexOnly::contains));
        assertEquals("dmmessenger.format.color", missing("&aHello", Scope.MESSAGE, hexOnly::contains));
        assertEquals("dmmessenger.format.gradient", missing(GRADIENT, Scope.MESSAGE, hexOnly::contains));
        assertEquals("dmmessenger.customnickname.color", missing("&#680CC3Nick", Scope.NICKNAME, hexOnly::contains));
    }

    @Test void nameTagsAndLegacyCodesCannotBypassIndependentNamePermissions() {
        var messageRights = Set.of("dmmessenger.format.color", "dmmessenger.format.gradient", "dmmessenger.format.style");
        for (Scope scope : new Scope[]{Scope.NICKNAME, Scope.PREFIX, Scope.GROUP}) {
            for (String text : new String[]{"<red>Nick</red>", "<color:#680CC3>Nick</color>", "<#680CC3>Nick</#680CC3>"})
                assertEquals(scope.permission("color"), missing(text, scope, messageRights::contains));
            assertEquals(scope.permission("gradient"), missing(GRADIENT, scope, messageRights::contains));
            assertEquals(scope.permission("style"), missing("<bold>Nick</bold>", scope, messageRights::contains));
        }
    }

    @Test void embeddedSolidColorAndDecorationEachNeedTheirOwnGrant() {
        var gradientOnly = Set.of("dmmessenger.format.gradient");
        assertEquals("dmmessenger.format.color", missing(
                "<gradient:#000000:#FFFFFF>&CHello</gradient>", Scope.MESSAGE, gradientOnly::contains));
        assertEquals("dmmessenger.format.style", missing(
                "<gradient:#000000:#FFFFFF>&LHello</gradient>", Scope.MESSAGE, gradientOnly::contains));
        for (char code : "kKlLmMnNoO".toCharArray())
            assertEquals("dmmessenger.format.style", missing("&" + code + "Hello", Scope.MESSAGE, gradientOnly::contains));
    }

    @Test void nestedOrUnclosedNameScopesAreCheckedBeforePersistence() {
        assertEquals("dmmessenger.groups.color", missing(
                "<gradient:#000000:#FFFFFF><red>Name</red></gradient>", Scope.GROUP,
                Set.of("dmmessenger.groups.gradient")::contains));
        assertEquals("dmmessenger.customnickname.color", missing("<red>Nick", Scope.NICKNAME, node -> false));
        assertEquals("dmmessenger.format.color", missing("&&AHi", Scope.MESSAGE, node -> false));
    }

    @Test void groupActionsCheckOnlyAppearanceEditsAndPreservePlainDefaultCreation() {
        assertNull(missingGroupAction("CREATE", "Plain ☺", node -> false));
        assertNull(missingGroupAction("RENAME", "Plain", node -> false));
        assertNull(missingGroupAction("JOIN", "&aPassword", node -> false));
        assertNull(missingGroupAction("SEARCH", GRADIENT, node -> false));
        assertEquals("dmmessenger.groups.color", missingGroupAction("SET_COLOR", "#55FFFF", node -> false));
        assertEquals("dmmessenger.groups.gradient", missingGroupAction("CREATE", GRADIENT, node -> false));
        assertNull(missingGroupAction("SET_COLOR", "#680CC3", Set.of("dmmessenger.groups.color")::contains));
    }

    @Test void savedNicknameIsRecheckedAgainstLiveNameRightsWithoutUsingMessageRights() {
        Set<String> rights = new java.util.HashSet<>(Set.of("dmmessenger.customnickname",
                "dmmessenger.customnickname.gradient", "dmmessenger.format.color", "dmmessenger.format.gradient"));
        assertEquals(GRADIENT, nickname(GRADIENT, "Alex", rights::contains));
        assertEquals("#" + GRADIENT, nickname(GRADIENT, "Alex", rights::contains, "#"));
        rights.remove("dmmessenger.customnickname.gradient");
        assertEquals("Alex", nickname(GRADIENT, "Alex", rights::contains));
        assertEquals("Plain", nickname("Plain", "Alex", rights::contains));
        assertEquals("#Plain", nickname("#Plain", "Alex", rights::contains));
        rights.remove("dmmessenger.customnickname");
        assertEquals("Alex", nickname("Plain", "Alex", rights::contains));
        assertEquals("Alex", nickname("Plain", "Alex", rights::contains, "#"));
    }

    @Test void customPrefixReplacesTrustedFallbackOnlyWhileItsOwnRightsRemainGranted() {
        var rights = new java.util.HashSet<>(Set.of("dmmessenger.customprefix", "dmmessenger.customprefix.gradient"));
        assertEquals(GRADIENT + " ", prefix(GRADIENT, "[VIP]", rights::contains));
        assertEquals("[VIP]", prefix(null, "[VIP]", rights::contains));
        rights.remove("dmmessenger.customprefix.gradient");
        assertEquals("[VIP]", prefix(GRADIENT, "[VIP]", rights::contains));
        assertEquals("Plain ", prefix("Plain", "[VIP]", rights::contains));
        assertEquals("Plain ", prefix("Plain ", "[VIP]", rights::contains));
        rights.remove("dmmessenger.customprefix");
        assertEquals("[VIP]", prefix("Plain", "[VIP]", rights::contains));
        assertEquals("", prefix(null, null, rights::contains));
    }
}
