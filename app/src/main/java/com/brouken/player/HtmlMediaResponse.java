package com.brouken.player;

import java.io.IOException;
import java.util.regex.Pattern;

import okhttp3.Interceptor;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

/** Detects web pages returned in place of media, before the response reaches the media cache. */
final class HtmlMediaResponse implements Interceptor {
    private static final long PREFIX_BYTES = 512;
    private static final Pattern HTML_START = Pattern.compile(
            "\\A\\uFEFF?\\s*(?:(?:<!--.*?-->|<\\?xml\\s+.*?\\?>)\\s*)*+"
                    + "(?:<!doctype\\s+html|<(?:html|head|body|title|meta|script|style|form|div|h[1-6]))(?=[\\s>/])",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    @Override
    public Response intercept(Chain chain) throws IOException {
        final Response response = chain.proceed(chain.request());
        try {
            rejectHtml(response);
            return response;
        } catch (IOException | RuntimeException error) {
            response.close();
            throw error;
        }
    }

    private static void rejectHtml(final Response response) throws IOException {
        final ResponseBody body = response.body();
        if (!response.isSuccessful() || body == null) {
            return;
        }
        // A genuine range in the middle of a file has no document header to inspect.
        final String range = response.header("Content-Range");
        if (response.code() == 206 && (range == null || !range.regionMatches(true, 0, "bytes 0-", 0, 8))) {
            return;
        }
        if (mayStartWithMarkup(body.source().peek())
                && HTML_START.matcher(response.peekBody(PREFIX_BYTES).string()).find()) {
            throw new HtmlResponseException();
        }
    }

    private static boolean mayStartWithMarkup(final BufferedSource prefix) throws IOException {
        // Most media needs only its first byte checked, even if the server labelled it as text.
        for (int i = 0; i < PREFIX_BYTES && !prefix.exhausted(); i++) {
            final int b = prefix.readByte() & 0xFF;
            if (b == '<' || b == 0xEF) { // '<' or the first byte of a UTF-8 BOM
                return true;
            }
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n' && b != '\f') {
                return false;
            }
        }
        return false;
    }

    static boolean caused(final Throwable failure) {
        for (Throwable cause = failure; cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            if (cause instanceof HtmlResponseException) {
                return true;
            }
        }
        return false;
    }

    private static final class HtmlResponseException extends IOException {
        HtmlResponseException() {
            super("HTTP response contained an HTML page instead of media");
        }
    }
}
