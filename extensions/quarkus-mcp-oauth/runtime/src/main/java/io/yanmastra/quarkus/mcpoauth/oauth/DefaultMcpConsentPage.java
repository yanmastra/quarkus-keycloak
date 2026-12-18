package io.yanmastra.quarkus.mcpoauth.oauth;

import io.quarkus.arc.DefaultBean;
import io.yanmastra.quarkus.mcpoauth.McpConsentPage;
import io.yanmastra.quarkus.mcpoauth.McpTenant;
import jakarta.enterprise.context.ApplicationScoped;

/** Plain pages, used until the application provides its own {@link McpConsentPage}. */
@DefaultBean
@ApplicationScoped
public class DefaultMcpConsentPage implements McpConsentPage {

    private static final String STYLE = """
            body{margin:0;font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;background:#f4f4f5;color:#18181b}
            main{max-width:440px;margin:48px auto;padding:0 16px}
            .card{background:#fff;border:1px solid #e4e4e7;border-radius:12px;padding:24px}
            h1{font-size:20px;margin:0 0 12px}
            p{line-height:1.5;margin:0 0 12px}
            .host{font-family:ui-monospace,monospace;background:#f4f4f5;padding:2px 6px;border-radius:4px;word-break:break-all}
            fieldset{border:0;padding:0;margin:16px 0}
            legend{font-weight:600;margin-bottom:8px}
            label{display:flex;gap:8px;align-items:flex-start;margin:6px 0}
            .muted{color:#52525b;font-size:14px}
            .buttons{display:flex;gap:8px;margin-top:20px}
            button{flex:1;padding:10px;border-radius:8px;font-size:15px;cursor:pointer;border:1px solid #d4d4d8;background:#fff}
            button.allow{background:#18181b;color:#fff;border-color:#18181b}
            a{color:#2563eb}
            @media (prefers-color-scheme:dark){body{background:#18181b;color:#f4f4f5}.card{background:#27272a;border-color:#3f3f46}
            .host{background:#3f3f46}.muted{color:#a1a1aa}button{background:#27272a;color:#f4f4f5;border-color:#52525b}
            button.allow{background:#f4f4f5;color:#18181b}a{color:#93c5fd}}
            """;

    @Override
    public String consent(Consent c) {
        StringBuilder tenants = new StringBuilder();
        if (c.tenants().size() == 1) {
            McpTenant t = c.tenants().get(0);
            tenants.append("<input type=\"hidden\" name=\"tenant\" value=\"").append(esc(t.id())).append("\">")
                    .append("<p>For: <strong>").append(esc(t.name())).append("</strong></p>");
        } else {
            tenants.append("<fieldset><legend>For</legend>");
            boolean first = true;
            for (McpTenant t : c.tenants()) {
                tenants.append("<label><input type=\"radio\" name=\"tenant\" required value=\"").append(esc(t.id())).append('"')
                        .append(first ? " checked" : "").append("> ").append(esc(t.name())).append("</label>");
                first = false;
            }
            tenants.append("</fieldset>");
        }
        String write = c.offerWrite()
                ? "<label><input type=\"checkbox\" name=\"write\" value=\"on\"> Make changes</label>"
                : "";
        return page(c.applicationName(), "Connect " + c.appName(), """
                <h1>Connect %s?</h1>
                <p><strong>%s</strong> wants to use %s as you. Access goes to <span class="host">%s</span>.</p>
                <p class="muted">Only allow apps you trust. You can disconnect it at any time.</p>
                <form method="post" action="%s">
                <input type="hidden" name="request_token" value="%s">
                %s
                <fieldset><legend>It may</legend>
                <label><input type="checkbox" checked disabled> Read</label>
                %s
                </fieldset>
                <div class="buttons">
                <button type="submit" name="decision" value="deny">Deny</button>
                <button type="submit" name="decision" value="allow" class="allow">Allow</button>
                </div>
                </form>
                """.formatted(esc(c.appName()), esc(c.appName()), esc(c.applicationName()), esc(c.appHost()),
                esc(c.formAction()), esc(c.requestToken()), tenants, write));
    }

    @Override
    public String message(Message m) {
        String link = m.link() == null ? "" : "<p><a href=\"" + esc(m.link()) + "\">" + esc(m.linkText()) + "</a></p>";
        return page(m.applicationName(), m.title(), "<h1>" + esc(m.title()) + "</h1><p>" + esc(m.text()) + "</p>" + link);
    }

    private static String page(String applicationName, String title, String body) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + esc(title) + " - " + esc(applicationName) + "</title><style>" + STYLE + "</style></head>"
                + "<body><main><div class=\"card\">" + body + "</div></main></body></html>";
    }

    public static String esc(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(ch);
            }
        }
        return out.toString();
    }
}
