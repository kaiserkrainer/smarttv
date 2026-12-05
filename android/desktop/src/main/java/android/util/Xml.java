package android.util;

import org.kxml2.io.KXmlParser;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/** Desktop stand-in for Android's Xml: the same kXML pull parser Android uses. */
public final class Xml {
    private Xml() { }
    public static XmlPullParser newPullParser() {
        KXmlParser p = new KXmlParser();
        try { p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); } catch (XmlPullParserException ignored) { }
        return p;
    }
}
