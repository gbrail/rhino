/* -*- Mode: java; tab-width: 8; indent-tabs-mode: nil; c-basic-offset: 4 -*-
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

import java.io.IOException;
import java.io.Serial;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.LambdaConstructor;
import org.mozilla.javascript.LambdaFunction;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.TopLevel;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.VarScope;

/**
 * An example of a {@link LambdaFunction} that implements a simple subset of the JavaScript {@code
 * fetch} API, using the {@code java.net.http} package to perform the HTTP requests.
 *
 * <p>The supported subset is:
 *
 * <ul>
 *   <li>{@code fetch(url)} performs a GET request
 *   <li>{@code fetch(url, init)} where {@code init} is an object with an optional {@code method}
 *       property (default {@code GET}) and an optional {@code body} property
 *   <li>if the request {@code body} is a string it is sent as is, otherwise it is converted with
 *       {@code JSON.stringify} and sent with an {@code application/json} content type
 *   <li>the result is a {@code Response} object with the {@code status} and {@code ok} properties,
 *       a {@code text()} method that returns the raw response body, and a {@code json()} method
 *       that returns the response body parsed with {@code JSON.parse}
 *   <li>{@code Response} is also available as a constructor: {@code new Response(body, status)}
 * </ul>
 *
 * <p>Here's a shell session showing the fetch function in action:
 *
 * <pre>
 * js&gt; var r = fetch("https://example.com");
 * js&gt; r.status;
 * 200
 * js&gt; r.ok;
 * true
 * js&gt; r.text();
 * "&lt;!doctype html&gt;..."
 * js&gt; var j = fetch("https://httpbin.org/uuid");
 * js&gt; j.json().uuid;
 * "e69c265e-..."
 * js&gt; var p = fetch("https://httpbin.org/post", { method: "POST", body: { a: 1 } });
 * js&gt; p.json().json.a;
 * 1
 * </pre>
 *
 * <p>The function is registered in a scope with {@link #install(VarScope)}, which must be called
 * with a {@link Context} entered:
 *
 * <pre>
 * Context cx = Context.enter();
 * try {
 *     TopLevel scope = cx.initStandardObjects();
 *     Fetch.install(scope);
 *     Object result = cx.evaluateString(scope, "fetch('https://example.com/').text()", "&lt;cmd&gt;", 1, null);
 * } finally {
 *     Context.exit();
 * }
 * </pre>
 *
 * @see org.mozilla.javascript.LambdaFunction
 * @see org.mozilla.javascript.LambdaConstructor
 * @see <a href="https://developer.mozilla.org/en-US/docs/Web/API/Fetch_API">MDN: The Fetch API</a>
 */
public class Fetch {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    /**
     * Install the "fetch" function and the "Response" class in the given scope.
     *
     * @param scope the scope in which the "fetch" function and the "Response" class should be
     *     defined. There must be a {@link Context} entered for the current thread.
     */
    public static void install(VarScope scope) {
        Context cx = Context.getCurrentContext();

        LambdaConstructor response =
                new LambdaConstructor(scope, "Response", 2, Fetch::newResponse);
        response.definePrototypeMethod(scope, "text", 0, Fetch::textMethod);
        response.definePrototypeMethod(scope, "json", 0, Fetch::jsonMethod);
        response.definePrototypeProperty(cx, "status", Fetch::statusProperty);
        response.definePrototypeProperty(cx, "ok", Fetch::okProperty);
        ScriptableObject.putProperty(scope, "Response", response);

        ScriptableObject.putProperty(
                scope, "fetch", new LambdaFunction(scope, "fetch", 2, Fetch::doFetch));
    }

    /**
     * Main entry point.
     *
     * <p>Registers the "fetch" function and the "Response" class in a new scope. Without arguments,
     * prints information about the registered function. With a URL argument, performs a GET request
     * and prints the status and the response body.
     *
     * @param args an optional URL to fetch
     */
    public static void main(String[] args) {
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            TopLevel scope = cx.initStandardObjects();
            install(scope);

            String script;
            if (args.length > 0) {
                script =
                        "var r = fetch('"
                                + args[0]
                                + "');\n"
                                + "'status: ' + r.status + ', ok: ' + r.ok + '\\n' + r.text();";
            } else {
                script = "'fetch is a ' + typeof fetch + ' with ' + fetch.length + ' arguments';";
            }
            Object result = cx.evaluateString(scope, script, "<fetch-example>", 1, null);
            System.out.println(Context.toString(result));
        } finally {
            Context.exit();
        }
    }

    private static Object doFetch(Context cx, VarScope scope, Object thisObj, Object[] args) {
        if (args.length < 1) {
            throw new EvaluatorException("fetch requires a URL argument");
        }
        URI uri;
        try {
            uri = URI.create(Context.toString(args[0]));
        } catch (IllegalArgumentException e) {
            throw new EvaluatorException("fetch: " + e.getMessage());
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri);
        String method = "GET";
        Object body = null;
        if (args.length > 1 && args[1] instanceof Scriptable init) {
            Object m = init.get("method", init);
            if (m instanceof String s) {
                method = s.toUpperCase(Locale.ROOT);
            }
            Object b = init.get("body", init);
            if (!Undefined.isUndefined(b)) {
                body = b;
            }
        }

        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            if (body instanceof String s) {
                publisher = HttpRequest.BodyPublishers.ofString(s, StandardCharsets.UTF_8);
            } else {
                publisher =
                        HttpRequest.BodyPublishers.ofString(
                                toJson(cx, scope, body), StandardCharsets.UTF_8);
                builder.header("Content-Type", "application/json");
            }
        }
        builder.method(method, publisher);

        try {
            HttpResponse<String> response =
                    CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return newResponse(scope, response.statusCode(), response.body());
        } catch (IOException e) {
            throw new EvaluatorException("fetch failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EvaluatorException("fetch interrupted");
        }
    }

    private static Scriptable newResponse(Context cx, Object nt, VarScope scope, Object[] args) {
        String body = args.length > 0 ? Context.toString(args[0]) : "";
        int status = 200;
        if (args.length > 1 && !Undefined.isUndefined(args[1])) {
            status = (int) Context.toNumber(args[1]);
        }
        return new Response(status, body);
    }

    private static Response newResponse(VarScope scope, int status, String body) {
        Response result = new Response(status, body);
        result.setPrototype(ScriptableObject.getClassPrototype(scope, "Response"));
        result.setParentScope(scope);
        return result;
    }

    private static Object textMethod(Context cx, VarScope scope, Object thisObj, Object[] args) {
        return convert(thisObj).body;
    }

    private static Object jsonMethod(Context cx, VarScope scope, Object thisObj, Object[] args) {
        return ScriptableObject.callMethod(
                jsonObject(scope), "parse", new Object[] {convert(thisObj).body});
    }

    private static Object statusProperty(Scriptable self) {
        return convert(self).status;
    }

    private static Object okProperty(Scriptable self) {
        int status = convert(self).status;
        return status >= 200 && status < 300;
    }

    private static Response convert(Object thisObj) {
        return LambdaConstructor.convertThisObject(thisObj, Response.class);
    }

    private static String toJson(Context cx, VarScope scope, Object value) {
        Object result =
                ScriptableObject.callMethod(jsonObject(scope), "stringify", new Object[] {value});
        return Context.toString(result);
    }

    private static ScriptableObject jsonObject(VarScope scope) {
        Object json = scope.get("JSON", scope);
        if (!(json instanceof ScriptableObject)) {
            throw new EvaluatorException("fetch requires the JSON object to be available");
        }
        return (ScriptableObject) json;
    }

    /** Private constructor to prevent instantiation of this utility class. */
    private Fetch() {
        // Utility class - prevent instantiation
    }

    /** A Response object, holding the raw body and the status of an HTTP response. */
    private static final class Response extends ScriptableObject {
        @Serial private static final long serialVersionUID = 1L;

        private final int status;
        private final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public String getClassName() {
            return "Response";
        }
    }
}
