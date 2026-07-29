package com.llh.fastcommit.settings;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;

public final class SecretStore {
    private static final CredentialAttributes API_KEY =
            new CredentialAttributes("Fast Commit AI", "openai-compatible-api-key");

    private SecretStore() {
    }

    public static String getApiKey() {
        Credentials credentials = PasswordSafe.getInstance().get(API_KEY);
        if (credentials == null || credentials.getPasswordAsString() == null) {
            return "";
        }
        return credentials.getPasswordAsString();
    }

    public static void setApiKey(String apiKey) {
        String value = apiKey == null ? "" : apiKey.trim();
        PasswordSafe.getInstance().set(API_KEY, value.isEmpty() ? null : new Credentials(API_KEY.getUserName(), value));
    }
}
