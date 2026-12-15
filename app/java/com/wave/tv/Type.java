package com.wave.tv;

import android.graphics.Typeface;
import android.widget.TextView;

/**
 * Which typeface a piece of text gets, and why.
 *
 * Wave TV's chrome is monospace throughout, which reads as deliberate on a
 * label and as hard work on a sentence: at three metres a proportional face
 * is simply easier, and mono's even advance is a cost paid for nothing once
 * the text stops being a column of values.
 *
 * So the rule is by job, not by screen. Anything a viewer reads as a sentence
 * is prose. Anything they scan as a value — an address, a time, a count — or
 * read as chrome — a letterspaced caption, a footer hint — stays monospace,
 * where the even advance is what makes a column line up and a hint bar look
 * like a hint bar rather than a paragraph.
 *
 * The station's own player is not ours and is untouched by any of this.
 */
final class Type {

    private Type() {}

    /** A sentence: descriptions, prompts, empty states, headings. */
    static void prose(TextView t) {
        t.setTypeface(Typeface.DEFAULT);
    }

    /** A sentence that carries weight: a screen or row heading. */
    static void proseBold(TextView t) {
        t.setTypeface(Typeface.DEFAULT_BOLD);
    }

    /** A value or a piece of chrome: addresses, times, captions, hints. */
    static void data(TextView t) {
        t.setTypeface(Typeface.MONOSPACE);
    }

    /** A value that carries weight: the wordmark, a tuned station's name. */
    static void dataBold(TextView t) {
        t.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }
}
