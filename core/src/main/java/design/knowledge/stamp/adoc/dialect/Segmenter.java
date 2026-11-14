/*
 * Copyright 2026 knowledge.design
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package design.knowledge.stamp.adoc.dialect;

import design.knowledge.stamp.adoc.dialect.InlineMarkup.Element;
import design.knowledge.stamp.adoc.dialect.InlineMarkup.Span;
import design.knowledge.stamp.adoc.model.LineRange;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Splits a document's prose into sentences, the stored text segments of
 * {@code design-2026-10-21-stored-text-segments} (IKE-Network/ike-issues#1313), and lists the
 * inline elements each sentence holds.
 *
 * <p>Sentences are found within one {@link Flow} and never cross one. A boundary follows a
 * {@code .}, {@code ?} or {@code !}, with any closing quote or bracket, then whitespace, then a
 * character that is not a lowercase letter; a period after a known abbreviation or a single
 * capital initial is no boundary. These are the sentence rules of Unicode text segmentation (UAX
 * #29) as the corpus needs them. A boundary is found only between elements: an inline element is
 * atomic, and a footnote's content is split into sentences of its own, listed after the sentence
 * that holds the footnote.
 *
 * <p>Markup at an end does not hide it (IKE-Network/ike-issues#1381). An end that formatting
 * closes, {@code **Lead.** Body}, is an end after the formatting. A footnote, a hidden index term
 * or an anchor written right after the end belongs to the sentence it follows. An element that
 * shows nothing, a hidden index term or an anchor, is passed over when the boundary looks at what
 * starts the next sentence, and belongs to that sentence when a space separates it from the end.
 *
 * <p>Segmentation reads only the text, never where its lines break, so a document and the same
 * document reflowed segment alike: <em>reflow invariance</em>. A sentence's {@link
 * Sentence#text() text} is its source, markup included, with every run of whitespace collapsed to
 * one space, except that a hard line break ({@code " +"} at a line's end) keeps its newline.
 */
public final class Segmenter {

    private static final Set<String> ABBREVIATIONS = Set.of("e.g", "i.e", "etc", "vs", "cf", "dr", "mr", "ms", "mrs", "no",
            "fig", "al", "approx", "ca", "st", "jr", "sr", "inc", "ltd", "co", "p", "pp", "vol", "ed", "eds", "ch", "sec");
    private static final String CLOSERS = ")\"'”’]";
    /** The elements whose shown text ends a sentence when it ends with one: formatting and quotation. */
    private static final Set<Element> FORMATTING = Set.of(Element.STRONG, Element.EMPHASIS, Element.MONOSPACE, Element.HIGHLIGHT,
            Element.PHRASE, Element.SUPERSCRIPT, Element.SUBSCRIPT, Element.QUOTATION);

    /**
     * One sentence.
     *
     * @param flow    the flow it is in
     * @param start   its first character in the flow's text
     * @param end     one past its last
     * @param text    its source, whitespace normalized
     * @param note    the index in {@link Segmentation#inlines()} of the footnote it is the content of, or -1
     * @param inlines the indexes in {@link Segmentation#inlines()} of the elements it holds, in preorder
     */
    public record Sentence(Flow flow, int start, int end, String text, int note, List<Integer> inlines) {

        /** @return the 1-based lines it spans */
        public List<Integer> lines() {
            return flow.lines(start, end);
        }

        /**
         * Where a character of the flow lands in {@link #text()}: whitespace runs collapse, so a
         * reflow moves no column.
         *
         * @param offset an offset into the flow's text, from {@link #start()} to {@link #end()}
         * @return the column in the sentence's text, 0-based; {@code text().length()} at the end
         */
        public int column(int offset) {
            if (offset >= end) {
                return text.length();
            }
            // a sentinel after the prefix keeps its trailing whitespace counted as the one space it collapses to
            return normalize(flow.text().substring(start, Math.max(start, offset)) + "x").length() - 1;
        }

        /**
         * The flow offset of a column of {@link #text()}.
         *
         * @param column a column in the sentence's text, 0 to {@code text().length()}
         * @return the offset of that character in the flow's text; {@link #end()} at the end
         */
        public int offset(int column) {
            if (column >= text.length()) {
                return end;
            }
            for (int o = start; o < end; o++) {
                if (!Character.isWhitespace(flow.text().charAt(o)) && column(o) == column) {
                    return o;
                }
            }
            for (int o = start; o < end; o++) {                  // a column on a collapsed space: its run's first character
                if (column(o) == column) {
                    return o;
                }
            }
            return end;
        }

        /**
         * The characters of the sentence's text from {@code from} to {@code to}, as a stretch of the
         * file's lines: what a column-qualified annotation trailer names.
         *
         * @param from the first column in the sentence's text, inclusive
         * @param to   one past the last
         * @return the fragment, 1-based and inclusive
         */
        public LineRange.Fragment fragment(int from, int to) {
            if (from < 0 || to > text.length() || to <= from) {
                throw new IllegalArgumentException("no characters " + from + "-" + to + " in a sentence of " + text.length());
            }
            int first = offset(from);
            int last = offset(to - 1);
            return new LineRange.Fragment(flow.parts().get(flow.partAt(first)).line(),
                    flow.columnAt(first) + 1, flow.parts().get(flow.partAt(last)).line(), flow.columnAt(last) + 1);
        }
    }

    /**
     * One inline element.
     *
     * @param span     the parsed element, in its flow's offsets
     * @param sentence the index of the sentence it is in
     * @param parent   the index of the element it is nested in, or -1 at the top of its sentence
     * @param text     its source, whitespace normalized
     */
    public record Inline(Span span, int sentence, int parent, String text) {

        /** @return what kind of element it is */
        public Element element() {
            return span.element();
        }

        /** @return what pairs it across versions: its kind and its source */
        public String signature() {
            return span.element().name() + '\u0001' + text;
        }
    }

    /**
     * A document's sentences and inline elements, each list in the order identities are numbered
     * in: flow by flow, a sentence and then the sentences of its footnotes; an element after its
     * parent.
     *
     * @param sentences the sentences
     * @param inlines   the inline elements
     */
    public record Segmentation(List<Sentence> sentences, List<Inline> inlines) {

        /** @return the sentences' texts, in order */
        public List<String> texts() {
            return sentences.stream().map(Sentence::text).toList();
        }

        /** @return the inline elements' signatures, in order */
        public List<String> signatures() {
            return inlines.stream().map(Inline::signature).toList();
        }
    }

    private final List<Sentence> sentences = new ArrayList<>();
    private final List<Inline> inlines = new ArrayList<>();

    private Segmenter() {
    }

    /**
     * Segments a document.
     *
     * @param document the parse
     * @return its sentences and inline elements
     */
    public static Segmentation of(Document document) {
        return of(Flows.of(document));
    }

    /**
     * Segments flows.
     *
     * @param flows the flows, in document order
     * @return their sentences and inline elements
     */
    public static Segmentation of(List<Flow> flows) {
        Segmenter segmenter = new Segmenter();
        for (Flow flow : flows) {
            List<Span> spans = InlineMarkup.parse(flow.text());
            segmenter.sentences(flow, spans, 0, flow.text().length(), -1);
        }
        return new Segmentation(List.copyOf(segmenter.sentences), List.copyOf(segmenter.inlines));
    }

    /**
     * The sentence boundaries of a text: where each sentence starts and ends.
     *
     * @param text the text
     * @return {@code [start, end)} pairs, in order
     */
    public static List<int[]> sentences(String text) {
        List<Span> spans = InlineMarkup.parse(text);
        List<int[]> out = new ArrayList<>();
        for (int[] range : ranges(text, spans, 0, text.length())) {
            out.add(range);
        }
        return out;
    }

    /**
     * Collapses each run of whitespace to one space, keeping the newline of a hard line break.
     *
     * @param source the source text
     * @return the normalized text
     */
    public static String normalize(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (!Character.isWhitespace(c)) {
                out.append(c);
                i++;
                continue;
            }
            int j = i;
            boolean newline = false;
            while (j < source.length() && Character.isWhitespace(source.charAt(j))) {
                newline |= source.charAt(j) == '\n';
                j++;
            }
            boolean hardBreak = newline && i >= 2 && source.charAt(i - 1) == '+' && source.charAt(i - 2) == ' ';
            if (i > 0 && j < source.length()) {
                out.append(hardBreak ? '\n' : ' ');
            }
            i = j;
        }
        return out.toString();
    }

    private void sentences(Flow flow, List<Span> spans, int from, int to, int note) {
        String text = flow.text();
        for (int[] range : ranges(text, spans, from, to)) {
            int index = sentences.size();
            List<Integer> own = new ArrayList<>();
            List<Integer> notes = new ArrayList<>();
            for (Span span : spans) {
                if (span.start() >= range[0] && span.end() <= range[1]) {
                    collect(flow, span, index, -1, own, notes);
                }
            }
            sentences.add(new Sentence(flow, range[0], range[1], normalize(text.substring(range[0], range[1])), note, List.copyOf(own)));
            for (int footnote : notes) {
                Span span = inlines.get(footnote).span();
                if (!span.children().isEmpty()) {
                    sentences(flow, span.children(), span.children().getFirst().start(), span.children().getLast().end(), footnote);
                }
            }
        }
    }

    /** Lists an element and, except inside a footnote, its nested elements; a footnote is remembered for its own sentences. */
    private void collect(Flow flow, Span span, int sentence, int parent, List<Integer> own, List<Integer> notes) {
        if (span.isText()) {
            return;
        }
        int index = inlines.size();
        inlines.add(new Inline(span, sentence, parent, normalize(flow.text().substring(span.start(), span.end()))));
        own.add(index);
        if (span.element() == Element.FOOTNOTE) {
            notes.add(index);
            return;
        }
        for (Span child : span.children()) {
            collect(flow, child, sentence, index, own, notes);
        }
    }

    /**
     * The sentence ranges of {@code text[from, to)}, whose spans are given: cut only between
     * elements, trimmed of whitespace. An end is a terminal mark in a text run, or the terminal mark
     * the shown text of a formatting element ends with.
     */
    private static List<int[]> ranges(String text, List<Span> spans, int from, int to) {
        Map<Integer, Span> starts = new HashMap<>();
        for (Span span : spans) {
            starts.put(span.start(), span);
        }
        List<Integer> cuts = new ArrayList<>();
        for (Span span : spans) {
            if (span.end() <= from || span.start() >= to) {
                continue;
            }
            if (span.isText()) {
                for (int i = Math.max(from, span.start()); i < Math.min(to, span.end()); i++) {
                    if (terminal(text.charAt(i))) {
                        cut(text, starts, i, i + 1, to, cuts);
                    }
                }
            } else if (FORMATTING.contains(span.element()) && span.start() >= from && span.end() <= to) {
                int end = closingTerminal(text, span);
                if (end >= 0) {
                    cut(text, starts, end, span.end(), to, cuts);
                }
            }
        }
        List<int[]> ranges = new ArrayList<>();
        int start = from;
        for (int cut : cuts) {
            add(ranges, text, start, cut);
            start = cut;
        }
        add(ranges, text, start, to);
        return ranges;
    }

    /**
     * Adds the boundary that follows a terminal mark, if there is one: past any closing quote or
     * bracket and any footnote, hidden index term or anchor written against the end, there is
     * whitespace, and the first character after it that shows is not a lowercase letter, and the
     * mark is not the period of an abbreviation. The boundary is where that whitespace ends, so an
     * element that shows nothing between the end and the next sentence belongs to the next.
     *
     * @param mark  the index of the terminal mark
     * @param after the index just past the mark and the markup that closes around it
     */
    private static void cut(String text, Map<Integer, Span> starts, int mark, int after, int to, List<Integer> cuts) {
        int j = after;
        while (j < to) {
            Span against = starts.get(j);
            if (against != null && !against.isText()) {
                if (against.element() != Element.FOOTNOTE && !showsNothing(against)) {
                    break;
                }
                j = against.end();
            } else if (CLOSERS.indexOf(text.charAt(j)) >= 0) {
                j++;
            } else {
                break;
            }
        }
        if (j >= to || !Character.isWhitespace(text.charAt(j))) {
            return;
        }
        int k = j;
        while (k < to && Character.isWhitespace(text.charAt(k))) {
            k++;
        }
        int shown = k;
        while (shown < to) {
            Span silent = starts.get(shown);
            if (silent != null && showsNothing(silent)) {
                shown = silent.end();
            } else if (Character.isWhitespace(text.charAt(shown))) {
                shown++;
            } else {
                break;
            }
        }
        if (shown >= to || Character.isLowerCase(text.charAt(shown)) || (text.charAt(mark) == '.' && abbreviation(text, mark))) {
            return;
        }
        cuts.add(k);
    }

    private static boolean terminal(char c) {
        return c == '.' || c == '?' || c == '!';
    }

    /** Whether an element shows no text: a hidden index term or an anchor. */
    private static boolean showsNothing(Span span) {
        return span.element() == Element.ANCHOR
                || (span.element() == Element.INDEX_TERM && "no".equals(span.attributes().get("shown")));
    }

    /**
     * The terminal mark the shown text of a formatting element ends with, closing quotes and
     * brackets aside, looking through formatting nested at its end.
     *
     * @return the mark's index in the text, or -1 when its text does not end with one
     */
    private static int closingTerminal(String text, Span span) {
        List<Span> children = span.children();
        for (int c = children.size() - 1; c >= 0; c--) {
            Span child = children.get(c);
            if (child.isText()) {
                for (int i = child.end() - 1; i >= child.start(); i--) {
                    char ch = text.charAt(i);
                    if (CLOSERS.indexOf(ch) < 0) {
                        return terminal(ch) ? i : -1;
                    }
                }
            } else if (FORMATTING.contains(child.element())) {
                return closingTerminal(text, child);
            } else if (!showsNothing(child)) {
                return -1;
            }
        }
        return -1;
    }

    private static void add(List<int[]> ranges, String text, int from, int to) {
        while (from < to && Character.isWhitespace(text.charAt(from))) {
            from++;
        }
        while (to > from && Character.isWhitespace(text.charAt(to - 1))) {
            to--;
        }
        if (to > from) {
            ranges.add(new int[] {from, to});
        }
    }

    /** Whether the period at {@code dot} ends a known abbreviation or a capital initial. */
    private static boolean abbreviation(String text, int dot) {
        int b = dot;
        while (b > 0 && (Character.isLetter(text.charAt(b - 1)) || text.charAt(b - 1) == '.')) {
            b--;
        }
        String word = text.substring(b, dot).toLowerCase(Locale.ROOT);
        return ABBREVIATIONS.contains(word) || (word.length() == 1 && Character.isUpperCase(text.charAt(b)));
    }
}
