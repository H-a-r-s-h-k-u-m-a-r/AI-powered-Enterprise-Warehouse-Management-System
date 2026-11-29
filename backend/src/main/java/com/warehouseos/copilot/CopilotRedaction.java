package com.warehouseos.copilot;

import java.util.regex.Pattern;

public final class CopilotRedaction {
    private static final Pattern SECRET=Pattern.compile(
            "(?i)\\b(?:bearer\\s+[a-z0-9._~+/-]{8,}|(?:password|secret|(?:api|access|refresh)[ _-]?(?:key|token)|authorization)[\"']?\\s*[:=]\\s*(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s,;]+))"
            +"|\\beyJ[a-zA-Z0-9_-]{8,}\\.[a-zA-Z0-9_-]{8,}\\.[a-zA-Z0-9_-]{8,}"
            +"|\\b(?:sk-[a-zA-Z0-9_-]{12,}|AIza[a-zA-Z0-9_-]{30,})");
    private CopilotRedaction() {}

    public static String text(String input,int limit) {
        String safe=SECRET.matcher(input).replaceAll("[redacted]").replaceAll("[\\p{Cntrl}&&[^\\n\\t]]","");
        return safe.substring(0,Math.min(limit,safe.length())).strip();
    }
}
