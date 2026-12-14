package dev.utsvpn.android;

import java.util.Locale;

/** Inline messages shared with the plain Java SSH and file workers. */
final class UiText {
    private UiText() {}

    static String text(String english, String chinese) {
        return "zh".equals(Locale.getDefault().getLanguage()) ? chinese : english;
    }
}
