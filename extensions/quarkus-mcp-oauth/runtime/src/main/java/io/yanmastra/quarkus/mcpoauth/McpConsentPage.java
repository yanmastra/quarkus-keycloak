package io.yanmastra.quarkus.mcpoauth;

import java.util.List;

/**
 * The pages a user sees while connecting an AI app. The extension has a plain default; an application gives them its
 * own design by providing a bean of this type. Every text in the models comes from strangers or users and must be
 * escaped. The pages are sent with a policy that forbids framing.
 */
public interface McpConsentPage {

    /**
     * Asks the user whether the app may act for them.
     *
     * @param appHost        host that will receive the access, from the app's redirect address; show it prominently
     * @param tenants        tenants with agent access on; a choice when there are several
     * @param offerWrite     whether to offer "Make changes" as a tickable choice, unticked
     * @param formAction     where the form is posted
     * @param requestToken   hidden field {@code request_token}
     *                       <p>
     *                       The form posts {@code request_token}, {@code tenant}, {@code write=on} when ticked, and
     *                       {@code decision} with {@code allow} or {@code deny}.
     */
    record Consent(String applicationName, String appName, String appHost, List<McpTenant> tenants, boolean offerWrite,
                   String formAction, String requestToken) {
    }

    /**
     * An explanation instead of the consent: an error, nobody who may connect, or access switched off.
     *
     * @param link     local path to go on from, or null
     * @param linkText text of that link
     */
    record Message(String applicationName, String title, String text, String link, String linkText) {
    }

    String consent(Consent consent);

    String message(Message message);
}
