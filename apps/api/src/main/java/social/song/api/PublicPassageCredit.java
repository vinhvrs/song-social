package social.song.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;

final class PublicPassageCredit {
    private PublicPassageCredit() {}

    static Views.Credit read(ObjectMapper json, String evidence) {
        if (evidence == null) return null;
        try {
            // Only the fields intentionally marked public by the importer may cross this boundary.
            // Older records keep their attribution/review evidence private.
            JsonNode credit = json.readTree(evidence).path("publicCredit");
            String text = credit.path("text").textValue();
            if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > 1500
                    || text.codePoints().anyMatch(PublicPassageCredit::unsupported)) return null;
            return new Views.Credit(text, publicLink(credit.path("url").textValue()),
                    publicLink(credit.path("licenseUrl").textValue()));
        } catch (JsonProcessingException ignored) {
            return null; // Never expose raw evidence or log its contents.
        }
    }

    private static boolean unsupported(int codePoint) {
        int type = Character.getType(codePoint);
        return codePoint != '\r' && codePoint != '\n' && codePoint != '\t'
                && (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE);
    }

    private static String publicLink(String url) {
        if (url == null || url.length() > 2000) return null;
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443) ? url : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
