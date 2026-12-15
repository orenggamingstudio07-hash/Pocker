package com.poker.operations;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OperatorGameTypeTest {

    @Test
    void supportsAllGuideGameTypesAndTransferTypes() {
        assertEquals(1, OperatorGameType.from("bet").transferType());
        assertEquals(1, OperatorGameType.from("win").transferType());
        assertEquals(1, OperatorGameType.from("spin").transferType());
        assertEquals(1, OperatorGameType.from("freespin").transferType());
        assertEquals(1, OperatorGameType.from("bonus").transferType());
        assertEquals(1, OperatorGameType.from("gamble").transferType());
        assertEquals(1, OperatorGameType.from("gamble_collect").transferType());
        assertEquals(1, OperatorGameType.from("tip").transferType());
        assertEquals(1, OperatorGameType.from("commission").transferType());
        assertEquals(2, OperatorGameType.from("refund").transferType());

        OperatorGameType.BET.validate(BigDecimal.TEN, BigDecimal.ZERO, 1);
        OperatorGameType.WIN.validate(BigDecimal.ZERO, BigDecimal.ZERO, 1);
        OperatorGameType.WIN.validate(BigDecimal.ZERO, BigDecimal.valueOf(25), 1);
        OperatorGameType.COMMISSION.validate(BigDecimal.ONE, BigDecimal.ZERO, 1);
        OperatorGameType.REFUND.validate(BigDecimal.TEN, BigDecimal.ZERO, 2);
    }

    @Test
    void rejectsInvalidAmountsOrTransferTypes() {
        assertThrows(IllegalArgumentException.class, () -> OperatorGameType.BET.validate(BigDecimal.ZERO, BigDecimal.TEN, 1));
        assertThrows(IllegalArgumentException.class, () -> OperatorGameType.WIN.validate(BigDecimal.ONE, BigDecimal.TEN, 1));
        assertThrows(IllegalArgumentException.class, () -> OperatorGameType.REFUND.validate(BigDecimal.TEN, BigDecimal.ZERO, 1));
    }
}
