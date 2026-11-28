package com.jarvis.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.URLSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class MessageRenderer {
    private static final int TEXT = 0xffe6eaf0;
    private static final int MUTED = 0xff8993a2;
    private static final int CODE_BG = 0xff11151b;
    private static final int BORDER = 0xff252c36;
    private static final int BLUE = 0xff93c5fd;
    private static final int GREEN = 0xff86efac;
    private static final int AMBER = 0xfffcd34d;
    private static final int PURPLE = 0xffc4b5fd;

    private MessageRenderer() {
    }

    static LinearLayout render(Context context, String markdown) {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setFocusable(false);

        String[] lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        int index = 0;
        while (index < lines.length) {
            if (lines[index].trim().isEmpty()) {
                index++;
                continue;
            }

            String trimmed = lines[index].trim();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                String fence = trimmed.substring(0, 3);
                String language = trimmed.substring(3).trim().split("\\s+", 2)[0];
                StringBuilder source = new StringBuilder();
                index++;
                while (index < lines.length && !lines[index].trim().startsWith(fence)) {
                    if (source.length() > 0) source.append('\n');
                    source.append(lines[index++]);
                }
                if (index < lines.length) index++;
                content.addView(codeBlock(context, source.toString(), language));
                continue;
            }

            int headingLevel = headingLevel(trimmed);
            if (headingLevel > 0) {
                TextView heading = bodyText(context, inline(trimmed.substring(headingLevel).trim()));
                heading.setTextColor(0xfff6f7f9);
                heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                heading.setTextSize(headingLevel <= 2 ? 22 : 18);
                addBlock(content, heading, 12, 4);
                index++;
                continue;
            }

            if (trimmed.matches("(-{3,}|_{3,}|\\*{3,})")) {
                View divider = new View(context);
                divider.setBackgroundColor(BORDER);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1));
                params.setMargins(0, dp(context, 14), 0, dp(context, 14));
                content.addView(divider, params);
                index++;
                continue;
            }

            if (trimmed.startsWith(">")) {
                StringBuilder quote = new StringBuilder();
                while (index < lines.length && lines[index].trim().startsWith(">")) {
                    if (quote.length() > 0) quote.append('\n');
                    quote.append(lines[index++].trim().replaceFirst("^>\\s?", ""));
                }
                LinearLayout quoteBox = new LinearLayout(context);
                quoteBox.setOrientation(LinearLayout.HORIZONTAL);
                quoteBox.setBackgroundColor(CODE_BG);
                View stripe = new View(context);
                stripe.setBackgroundColor(BLUE);
                quoteBox.addView(stripe, new LinearLayout.LayoutParams(dp(context, 3),
                        LinearLayout.LayoutParams.MATCH_PARENT));
                TextView quoteText = bodyText(context, inline(quote.toString()));
                quoteText.setPadding(dp(context, 12), dp(context, 10), dp(context, 10), dp(context, 10));
                quoteBox.addView(quoteText);
                addBlock(content, quoteBox, 8, 8);
                continue;
            }

            if (isListItem(trimmed)) {
                boolean ordered = Character.isDigit(trimmed.charAt(0));
                int itemNumber = 1;
                while (index < lines.length && isListItem(lines[index].trim())) {
                    String item = lines[index++].trim().replaceFirst("^(?:[-+*]|\\d+[.)])\\s+", "");
                    TextView listItem = bodyText(context, inline(item));
                    listItem.setText(TextUtils.concat(
                            styled(ordered ? (itemNumber++) + ".  " : "•  ", MUTED),
                            listItem.getText()));
                    listItem.setPadding(dp(context, 4), dp(context, 2), 0, dp(context, 2));
                    content.addView(listItem);
                }
                addBottomSpace(context, content, 4);
                continue;
            }

            StringBuilder paragraph = new StringBuilder(lines[index++].trim());
            while (index < lines.length && !lines[index].trim().isEmpty()
                    && !isBlockStart(lines[index].trim())) {
                paragraph.append('\n').append(lines[index++].trim());
            }
            addBlock(content, bodyText(context, inline(paragraph.toString())), 0, 8);
        }
        return content;
    }

    private static TextView bodyText(Context context, CharSequence text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(TEXT);
        view.setTextSize(15);
        view.setLineSpacing(dp(context, 3), 1f);
        view.setMovementMethod(LinkMovementMethod.getInstance());
        return view;
    }

    private static LinearLayout codeBlock(Context context, String source, String language) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(context, CODE_BG, BORDER, 14));

        LinearLayout toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(context, 13), dp(context, 7), dp(context, 9), dp(context, 7));
        TextView lang = new TextView(context);
        lang.setText(language.isEmpty() ? "code" : language.toLowerCase(Locale.ROOT));
        lang.setTextColor(MUTED);
        lang.setTextSize(12);
        lang.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        toolbar.addView(lang, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout copy = new LinearLayout(context);
        copy.setGravity(Gravity.CENTER);
        copy.setPadding(dp(context, 8), dp(context, 5), dp(context, 9), dp(context, 5));
        copy.setBackground(roundRect(context, 0xff1a2029, BORDER, 9));
        IconView copyIcon = new IconView(context, "copy", 0xffd0d5dd);
        copy.addView(copyIcon, new LinearLayout.LayoutParams(dp(context, 15), dp(context, 15)));
        TextView copyLabel = new TextView(context);
        copyLabel.setText("Copier");
        copyLabel.setTextColor(0xffd0d5dd);
        copyLabel.setTextSize(12);
        LinearLayout.LayoutParams copyLabelParams = new LinearLayout.LayoutParams(-2, -2);
        copyLabelParams.leftMargin = dp(context, 5);
        copy.addView(copyLabel, copyLabelParams);
        copy.setOnClickListener(view -> {
            ClipboardManager clipboard = (ClipboardManager)
                    context.getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("Code JARVIS", source));
            Toast.makeText(context, "Code copié", Toast.LENGTH_SHORT).show();
        });
        toolbar.addView(copy);
        card.addView(toolbar);

        View divider = new View(context);
        divider.setBackgroundColor(BORDER);
        card.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1)));

        HorizontalScrollView horizontal = new HorizontalScrollView(context);
        horizontal.setFillViewport(false);
        horizontal.setHorizontalScrollBarEnabled(false);
        TextView code = new TextView(context);
        code.setText(highlight(source, language));
        code.setTextColor(TEXT);
        code.setTextSize(13);
        code.setTypeface(Typeface.MONOSPACE);
        code.setLineSpacing(dp(context, 2), 1f);
        code.setTextIsSelectable(true);
        code.setPadding(dp(context, 14), dp(context, 13), dp(context, 14), dp(context, 13));
        horizontal.addView(code, new HorizontalScrollView.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(horizontal);
        return card;
    }

    private static CharSequence inline(String source) {
        String expression = "\\*\\*(.+?)\\*\\*|__(.+?)__|`([^`]+)`|\\*(.+?)\\*|_(.+?)_|\\[([^\\]]+)]\\((https?://[^\\s)]+)\\)";
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(expression).matcher(source);
        SpannableStringBuilder result = new SpannableStringBuilder();
        int cursor = 0;
        while (matcher.find()) {
            result.append(source, cursor, matcher.start());
            int group = 0;
            for (int candidate = 1; candidate <= 6; candidate++) {
                if (matcher.group(candidate) != null) {
                    group = candidate;
                    break;
                }
            }
            if (group == 0) {
                cursor = matcher.end();
                continue;
            }
            String value = matcher.group(group);
            int start = result.length();
            result.append(value);
            int end = result.length();
            if (group == 1 || group == 2) {
                result.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (group == 3) {
                result.setSpan(new TypefaceSpanCompat(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                result.setSpan(new ForegroundColorSpan(GREEN), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                result.setSpan(new BackgroundColorSpan(CODE_BG), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (group == 4 || group == 5) {
                result.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (group == 6) {
                result.setSpan(new URLSpan(matcher.group(7)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                result.setSpan(new ForegroundColorSpan(BLUE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            cursor = matcher.end();
        }
        result.append(source, cursor, source.length());
        return result;
    }

    private static SpannableString highlight(String source, String language) {
        SpannableString result = new SpannableString(source);
        Set<String> keywords = keywords(language);
        int index = 0;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (startsComment(source, index, language)) {
                int end = source.indexOf('\n', index);
                color(result, index, end < 0 ? source.length() : end, MUTED);
                index = end < 0 ? source.length() : end;
                continue;
            }
            if (current == '"' || current == '\'') {
                char delimiter = current;
                int end = index + 1;
                while (end < source.length()) {
                    if (source.charAt(end) == '\\') {
                        end = Math.min(end + 2, source.length());
                    } else if (source.charAt(end++) == delimiter) {
                        break;
                    }
                }
                color(result, index, end, GREEN);
                index = end;
                continue;
            }
            if (Character.isDigit(current)) {
                int end = index + 1;
                while (end < source.length()
                        && (Character.isLetterOrDigit(source.charAt(end))
                        || source.charAt(end) == '.' || source.charAt(end) == '_')) end++;
                color(result, index, end, AMBER);
                index = end;
                continue;
            }
            if (Character.isLetter(current) || current == '_' || current == '$') {
                int end = index + 1;
                while (end < source.length()) {
                    char next = source.charAt(end);
                    if (!Character.isLetterOrDigit(next) && next != '_' && next != '$') break;
                    end++;
                }
                String word = source.substring(index, end).toLowerCase(Locale.ROOT);
                if (keywords.contains(word)) {
                    color(result, index, end, PURPLE);
                } else {
                    int next = end;
                    while (next < source.length() && Character.isWhitespace(source.charAt(next))) next++;
                    if (next < source.length() && source.charAt(next) == '(') {
                        color(result, index, end, BLUE);
                    }
                }
                index = end;
                continue;
            }
            index++;
        }
        return result;
    }

    private static boolean startsComment(String text, int index, String language) {
        String lang = language.toLowerCase(Locale.ROOT);
        if (text.startsWith("//", index) && Arrays.asList(
                "js", "javascript", "ts", "typescript", "java", "c", "cpp", "go", "rust").contains(lang)) {
            return true;
        }
        if (text.startsWith("--", index) && lang.equals("sql")) return true;
        if ((text.charAt(index) == '#' && Arrays.asList(
                "python", "py", "bash", "sh", "yaml", "yml", "powershell", "ps1").contains(lang))
                || (text.charAt(index) == ';' && Arrays.asList("asm", "assembly", "nasm").contains(lang))) {
            return true;
        }
        return false;
    }

    private static Set<String> keywords(String language) {
        String common = "if else return true false null none class function def import from for while try catch "
                + "throw new const let var public private static void int string async await";
        String extra = switch (language.toLowerCase(Locale.ROOT)) {
            case "python", "py" -> "and as assert break continue elif except finally global in is lambda not or pass raise with yield self";
            case "java", "kotlin", "kt" -> "boolean byte char double enum extends final implements interface long package protected short super synchronized this";
            case "js", "javascript", "ts", "typescript" -> "export default typeof instanceof undefined delete switch case break";
            case "c", "cpp", "c++" -> "auto bool char constexpr namespace operator struct template typedef typename using unsigned virtual";
            case "rust" -> "as async await break const crate dyn enum extern fn impl in let loop match mod move mut pub ref self trait type unsafe use";
            case "go" -> "chan defer fallthrough func go goto map range select struct type";
            case "sql" -> "select insert update delete create alter drop table where join on group by order having limit values";
            case "bash", "sh", "shell" -> "do done elif esac fi in then until";
            default -> "";
        };
        Set<String> set = new HashSet<>();
        for (String word : (common + " " + extra).split("\\s+")) set.add(word);
        return set;
    }

    private static void color(SpannableString text, int start, int end, int color) {
        if (end > start) {
            text.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static CharSequence styled(String value, int color) {
        SpannableString result = new SpannableString(value);
        color(result, 0, value.length(), color);
        return result;
    }

    private static int headingLevel(String value) {
        int count = 0;
        while (count < value.length() && count < 6 && value.charAt(count) == '#') count++;
        return count > 0 && count < value.length() && Character.isWhitespace(value.charAt(count))
                ? count : 0;
    }

    private static boolean isListItem(String value) {
        return value.matches("^(?:[-+*]|\\d+[.)])\\s+.*");
    }

    private static boolean isBlockStart(String value) {
        return headingLevel(value) > 0 || value.startsWith("```") || value.startsWith("~~~")
                || value.startsWith(">") || isListItem(value);
    }

    private static void addBlock(LinearLayout parent, View child, int topDp, int bottomDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(parent.getContext(), topDp), 0, dp(parent.getContext(), bottomDp));
        parent.addView(child, params);
    }

    private static void addBottomSpace(Context context, LinearLayout parent, int heightDp) {
        View space = new View(context);
        parent.addView(space, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, heightDp)));
    }

    private static android.graphics.drawable.GradientDrawable roundRect(
            Context context, int fill, int stroke, int radiusDp) {
        android.graphics.drawable.GradientDrawable drawable = new android.graphics.drawable.GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radiusDp));
        drawable.setStroke(dp(context, 1), stroke);
        return drawable;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static final class TypefaceSpanCompat extends android.text.style.TypefaceSpan {
        TypefaceSpanCompat() {
            super("monospace");
        }
    }
}
