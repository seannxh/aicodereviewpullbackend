package com.sean.code_review.security;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class DataCipherTest {

    static final String KEY = key(1);
    static final String NEXT = key(2);

    /** A test key, the same one every time. Real ones are random. */
    static String key(int fill) {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) fill);
        return Base64.getEncoder().encodeToString(key);
    }

    @Test
    void whatIsLockedOpensAgainAndNeverLooksTheSameTwice() {
        var cipher = new DataCipher(KEY, "");
        String locked = cipher.lock("SQL injection in A.java ✓", "reviews.summary");

        assertTrue(locked.startsWith("locked:v1:"));
        assertFalse(locked.contains("SQL"));
        assertNotEquals(locked, cipher.lock("SQL injection in A.java ✓", "reviews.summary"));
        assertEquals("SQL injection in A.java ✓", cipher.open(locked, "reviews.summary"));
        assertEquals("", cipher.open(cipher.lock("", "p"), "p"));
        assertNull(cipher.lock((String) null, "p"));
    }

    @Test
    void aChangedOrMovedValueDoesNotOpen() {
        var cipher = new DataCipher(KEY, "");
        String locked = cipher.lock("text", "reviews.summary");
        char last = locked.charAt(locked.length() - 6);
        String changed = locked.substring(0, locked.length() - 6) + (last == 'A' ? 'B' : 'A') + locked.substring(locked.length() - 5);

        assertThrows(IllegalStateException.class, () -> cipher.open(changed, "reviews.summary"));
        assertThrows(IllegalStateException.class, () -> cipher.open(locked, "review_comments.comment"));
    }

    @Test
    void afterASwapTheOldKeyStillOpensAndTheNewOneLocks() {
        String before = new DataCipher(KEY, "").lock("text", "p");
        var swapped = new DataCipher(NEXT, KEY);

        assertEquals("text", swapped.open(before, "p"));
        assertTrue(swapped.lock("text", "p").startsWith(swapped.currentPrefix()));
        assertFalse(before.startsWith(swapped.currentPrefix()));
        assertThrows(IllegalStateException.class, () -> new DataCipher(NEXT, "").open(before, "p"));
    }

    @Test
    void withoutAKeyTextStaysReadable() {
        var cipher = new DataCipher("", "");
        assertFalse(cipher.isOn());
        assertEquals("text", cipher.lock("text", "p"));
        assertEquals("text", cipher.open("text", "p"));
    }

    @Test
    void aBadKeyIsRefusedWithoutShowingIt() {
        for (String bad : new String[] {"short", "not base64 !!", Base64.getEncoder().encodeToString(new byte[16])}) {
            var e = assertThrows(IllegalStateException.class, () -> new DataCipher(bad, ""));
            assertTrue(e.getMessage().contains("DATA_ENCRYPTION_KEY"));
            assertFalse(e.getMessage().contains(bad));
        }
        assertThrows(IllegalStateException.class, () -> new DataCipher("", KEY));
    }

    @Test
    void onlyThisServerCanSign() {
        var cipher = new DataCipher(KEY, "");
        assertTrue(cipher.isSigned("id", cipher.sign("id")));
        assertFalse(cipher.isSigned("other", cipher.sign("id")));
        assertFalse(cipher.isSigned("id", new DataCipher(NEXT, "").sign("id")));
        assertTrue(new DataCipher(NEXT, KEY).isSigned("id", cipher.sign("id")));
    }
}
