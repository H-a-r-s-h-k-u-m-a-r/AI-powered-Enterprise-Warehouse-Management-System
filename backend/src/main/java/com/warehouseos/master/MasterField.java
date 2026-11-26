package com.warehouseos.master;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

record MasterField(String key, String column, Kind kind, boolean required, int length, List<String> choices) {
    enum Kind { TEXT, CODE, ID, BOOLEAN, INTEGER, DECIMAL, CHOICE }

    static MasterField field(String key, Kind kind, boolean required, int length) {
        return new MasterField(key, key.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT),
                kind, required, length, List.of());
    }

    static MasterField choice(String key, boolean required, String... choices) {
        var field = field(key, Kind.CHOICE, required, 0);
        return new MasterField(key, field.column, Kind.CHOICE, required, 0, List.of(choices));
    }

    Object parse(Object input) {
        if (input == null || input instanceof String text && text.isBlank()) {
            if (required) throw new IllegalArgumentException("This field is required.");
            return null;
        }
        return switch (kind) {
            case TEXT -> text(input, length);
            case CODE -> {
                String code = text(input, length).toUpperCase(Locale.ROOT);
                if (!code.matches("[A-Z0-9][A-Z0-9._-]*")) {
                    throw new IllegalArgumentException("Use letters, numbers, periods, underscores or hyphens.");
                }
                yield code;
            }
            case ID -> positiveId(input);
            case BOOLEAN -> {
                if (!(input instanceof Boolean)) throw new IllegalArgumentException("Use true or false.");
                yield input;
            }
            case INTEGER -> {
                long value = positiveId(input);
                if (value > Integer.MAX_VALUE) throw new IllegalArgumentException("Use a positive 32-bit integer.");
                yield (int) value;
            }
            case DECIMAL -> decimal(input);
            case CHOICE -> {
                if (!(input instanceof String choice) || !choices.contains(choice)) {
                    throw new IllegalArgumentException("Choose one of " + String.join(", ", choices) + ".");
                }
                yield input;
            }
        };
    }

    Object format(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal decimal) return decimal.stripTrailingZeros().toPlainString();
        return kind == Kind.ID ? value.toString() : value;
    }

    private static String text(Object value, int length) {
        if (!(value instanceof String text) || text.strip().length() > length || text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Use up to " + length + " characters.");
        }
        return text.strip();
    }

    private static long positiveId(Object input) {
        String text = input.toString();
        if (text.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                // Report one field error for out-of-range identifiers.
            }
        }
        throw new IllegalArgumentException("Use a positive whole number.");
    }

    private static BigDecimal decimal(Object input) {
        if (!(input instanceof String text) || !text.matches("-?[0-9]{1,12}(\\.[0-9]{1,6})?")) {
            throw new IllegalArgumentException("Use a decimal string with up to 12 whole and 6 fractional digits.");
        }
        return new BigDecimal(text);
    }
}
