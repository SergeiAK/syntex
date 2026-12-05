package com.brouken.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class HtmlMediaResponseTest {
    private static final Request REQUEST = new Request.Builder().url("https://media.example/video").build();
    private static final String HTML = "\ufeff \r\n<!-- expired -->\n<!DOCTYPE HTML><html></html>";

    @Test
    public void detectsThePageEvenWhenLabelledAsVideo() {
        for (final String type : new String[] {"text/html", "application/octet-stream", "video/mp4"}) {
            final IOException error = assertThrows(IOException.class, () -> open(200, type, HTML, null));
            assertTrue(HtmlMediaResponse.caused(new IOException(error)));
        }
        assertTrue(HtmlMediaResponse.caused(assertThrows(IOException.class,
                () -> open(200, "text/html", "<form>Sign in</form>", null))));
    }

    @Test
    public void peekingDoesNotConsumeOrRejectPlayableBodies() throws IOException {
        assertBody(200, "application/octet-stream", "\u0000\u0000\u0000\u0018ftypmp42", null);
        assertBody(200, "text/html", "#EXTM3U\n#EXT-X-ENDLIST\n", null);
        assertBody(200, "application/dash+xml", "<?xml version=\"1.0\"?><MPD></MPD>", null);
    }

    @Test
    public void preservesHttpErrorsAndRangesAwayFromTheStart() throws IOException {
        assertBody(403, "text/html", HTML, null);
        assertBody(206, "application/octet-stream", HTML, "bytes 64-127/128");
        final IOException error = assertThrows(IOException.class,
                () -> open(206, "text/html", HTML, "bytes 0-63/128"));
        assertTrue(HtmlMediaResponse.caused(error));
    }

    private static void assertBody(final int code, final String contentType, final String body,
                                   final String range) throws IOException {
        try (Response response = open(code, contentType, body, range)) {
            assertEquals(code, response.code());
            assertArrayEquals(body.getBytes(StandardCharsets.UTF_8), response.body().bytes());
        }
    }

    private static Response open(final int code, final String contentType, final String body,
                                 final String range) throws IOException {
        // The last interceptor supplies a synthetic server response; no real connection is opened.
        final OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(new HtmlMediaResponse())
                .addInterceptor(chain -> {
                    final Response.Builder response = new Response.Builder().request(chain.request())
                            .protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                            .body(ResponseBody.create(body, MediaType.get(contentType)));
                    return (range == null ? response : response.header("Content-Range", range)).build();
                })
                .build();
        return client.newCall(REQUEST).execute();
    }
}
