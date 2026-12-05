package android.text;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Desktop stand-in for Android's Html.fromHtml: HTML to plain text (tags dropped, entities decoded). */
public final class Html {
    public static final int FROM_HTML_MODE_LEGACY = 0, FROM_HTML_MODE_COMPACT = 63;
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);");
    private static final Map<String, String> NAMED = new HashMap<>();
    static {
        String[] pairs = {
            "amp", "&", "lt", "<", "gt", ">", "quot", "\"", "apos", "'", "nbsp", "\u00a0", "ndash", "\u2013", "mdash", "\u2014",
            "hellip", "\u2026", "lsquo", "\u2018", "rsquo", "\u2019", "ldquo", "\u201c", "rdquo", "\u201d", "bull", "\u2022",
            "middot", "\u00b7", "copy", "\u00a9", "reg", "\u00ae", "trade", "\u2122", "pound", "\u00a3", "euro", "\u20ac",
            "eacute", "\u00e9", "egrave", "\u00e8", "ecirc", "\u00ea", "euml", "\u00eb", "aacute", "\u00e1", "agrave", "\u00e0",
            "acirc", "\u00e2", "auml", "\u00e4", "aring", "\u00e5", "oacute", "\u00f3", "ograve", "\u00f2", "ocirc", "\u00f4",
            "ouml", "\u00f6", "uacute", "\u00fa", "ugrave", "\u00f9", "ucirc", "\u00fb", "uuml", "\u00fc", "iacute", "\u00ed",
            "igrave", "\u00ec", "icirc", "\u00ee", "iuml", "\u00ef", "ccedil", "\u00e7", "ntilde", "\u00f1", "szlig", "\u00df",
            "Eacute", "\u00c9", "Aacute", "\u00c1", "Oacute", "\u00d3", "Uacute", "\u00da", "Ouml", "\u00d6", "Uuml", "\u00dc",
            "Auml", "\u00c4", "deg", "\u00b0", "frac12", "\u00bd", "times", "\u00d7",
        };
        for (int i = 0; i < pairs.length; i += 2) NAMED.put(pairs[i], pairs[i + 1]);
    }
    private Html() { }

    public static CharSequence fromHtml(String source, int flags) {
        if (source == null) return "";
        String s = source.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1\\s*>", "");
        s = s.replaceAll("\\s+", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</p\\s*>|</div\\s*>|</h[1-6]\\s*>", "\n\n").replaceAll("(?i)<li[^>]*>", "\n\u2022 ");
        s = s.replaceAll("<[^>]*>", "");
        return decode(s).replaceAll(" *\n *", "\n").replaceAll("\n{3,}", "\n\n");
    }

    @SuppressWarnings("deprecation")
    public static CharSequence fromHtml(String source) { return fromHtml(source, FROM_HTML_MODE_LEGACY); }

    private static String decode(String s) {
        Matcher m = ENTITY.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String e = m.group(1), rep;
            try {
                if (e.startsWith("#x")) rep = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) rep = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else rep = NAMED.getOrDefault(e, m.group());
            } catch (IllegalArgumentException ex) { rep = m.group(); }
            m.appendReplacement(out, Matcher.quoteReplacement(rep));
        }
        m.appendTail(out);
        return out.toString();
    }
}
