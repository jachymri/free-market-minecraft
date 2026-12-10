package eco.coin;

import org.junit.jupiter.api.Test;

import static eco.coin.CoinCommands.parseAmount;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ParseAmountTest {
    @Test
    void parsesUnitsAndRejectsJunk() {
        assertEquals(100, parseAmount("100"));
        assertEquals(64, parseAmount("64LL"));
        assertEquals(2 * 4096, parseAmount("2l"));
        assertEquals(4096 + 5 * 64 + 10, parseAmount("1L 5C 10LL"));
        assertEquals(4096 + 5 * 64, parseAmount("1L5C"));
        assertEquals(-1, parseAmount(""));
        assertEquals(-1, parseAmount("abc"));
        assertEquals(-1, parseAmount("5X"));
        assertEquals(-1, parseAmount("999999L"));          // over Integer.MAX_VALUE
        assertEquals(-1, parseAmount("99999999999999999")); // too many digits
    }
}
