package com.lowdragmc.kilagraph.graph.exec;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link GraphExecutor#convertNum} against {@code Number.xxxValue()}, every kind to every kind, on the
 * values where a conversion can go wrong: NaN and infinities into an integer, overflow, a long that a
 * double cannot hold (to float it must round once), negative zero.
 */
class ConvertNumTest {
    private static final byte[] KINDS = {
            GraphExecutor.KIND_FLOAT, GraphExecutor.KIND_DOUBLE, GraphExecutor.KIND_INT, GraphExecutor.KIND_LONG};

    private static final List<Number> VALUES = List.of(
            0f, -0f, 1.5f, -2.7f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 3e9f, Float.MAX_VALUE,
            2.7, -2.7, 1e300, Double.NaN, Double.NEGATIVE_INFINITY, 9007199254740993.0, 20_000_000.5,
            0, -1, Integer.MAX_VALUE, Integer.MIN_VALUE,
            9007199791611905L, Long.MAX_VALUE, Long.MIN_VALUE, 3_000_000_000L, -1L);

    @Test
    void everyKindConvertsAsNumberDoes() {
        for (Number value : VALUES) {
            byte from = kindOf(value);
            long bits = bitsOf(from, value);
            for (byte to : KINDS) {
                Object expected = switch (to) {
                    case GraphExecutor.KIND_FLOAT -> value.floatValue();
                    case GraphExecutor.KIND_DOUBLE -> value.doubleValue();
                    case GraphExecutor.KIND_INT -> value.intValue();
                    default -> value.longValue();
                };
                long converted = from == to ? bits : GraphExecutor.convertNum(from, to, bits);
                assertEquals(expected, GraphExecutor.boxed(to, converted),
                        () -> value + " (" + value.getClass().getSimpleName() + ") as kind " + to);
            }
        }
    }

    private static byte kindOf(Number n) {
        if (n instanceof Float) return GraphExecutor.KIND_FLOAT;
        if (n instanceof Double) return GraphExecutor.KIND_DOUBLE;
        if (n instanceof Integer) return GraphExecutor.KIND_INT;
        return GraphExecutor.KIND_LONG;
    }

    /** How the lanes hold each kind (writeNum / stageNum / VariableStore.putX). */
    private static long bitsOf(byte kind, Number n) {
        return switch (kind) {
            case GraphExecutor.KIND_FLOAT -> Float.floatToRawIntBits(n.floatValue());
            case GraphExecutor.KIND_DOUBLE -> Double.doubleToRawLongBits(n.doubleValue());
            case GraphExecutor.KIND_INT -> n.intValue();
            default -> n.longValue();
        };
    }
}
