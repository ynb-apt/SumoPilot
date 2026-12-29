package app.sumopilot.desktop;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

/**
 * What the user reads. The code says it in English; lang/de.txt and its like hold the translations. To add a
 * language, translate a copy of lang/de.txt and name it here.
 */
final class Text {
    /** Code and own name. */
    static final String[][] LANGUAGES = {{"en", "English"}, {"de", "Deutsch"}};
    /** The language chosen in the app; without a choice, that of the computer. */
    static final String LANGUAGE = known(Preferences.userRoot().node("sumopilot").get("language", Locale.getDefault().getLanguage()));
    static final Locale LOCALE = Locale.forLanguageTag(LANGUAGE);
    private static final Map<String, String> TRANSLATED = read(LANGUAGE);

    private Text() {}

    private static String known(String code) {
        for (String[] l : LANGUAGES) if (l[0].equals(code)) return code;
        return "en";
    }

    /** Each English line is followed by its translation, which begins with "= ". */
    private static Map<String, String> read(String language) {
        Map<String, String> found = new HashMap<>();
        if (language.equals("en")) return found;
        try (InputStream in = Text.class.getResourceAsStream("lang/" + language + ".txt");
                BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String english = null;
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (line.startsWith("= ")) found.put(english, line.substring(2));
                else english = line;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    /** @param values take the places of {0}, {1} and so on */
    static String t(String english, Object... values) {
        String text = TRANSLATED.getOrDefault(english, english);
        for (int i = 0; i < values.length; i++) text = text.replace("{" + i + "}", String.valueOf(values[i]));
        return text;
    }

    static String number(String format, double value) { return String.format(LOCALE, format, value); }
}
