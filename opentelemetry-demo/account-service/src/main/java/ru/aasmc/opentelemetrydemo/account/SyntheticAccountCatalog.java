package ru.aasmc.opentelemetrydemo.account;

import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class SyntheticAccountCatalog {

    private final Map<String, SyntheticAccount> byUsername = new HashMap<>();
    private final Map<String, SyntheticAccount> byUserId = new HashMap<>();

    SyntheticAccountCatalog() {
        for (int index = 0; index < 50; index++) {
            String suffix = String.format(Locale.ROOT, "%03d", index);
            register("user-" + suffix, "demo-password-" + suffix, String.format(Locale.ROOT, "%06d", index));
        }
        register("u-42", "secret", "123456");
    }

    PasswordCheck checkPassword(String username, String password) {
        SyntheticAccount account = byUsername.get(username);
        if (account == null) {
            return new PasswordCheck(username, false);
        }
        return new PasswordCheck(
                account.userId(), MessageDigest.isEqual(account.passwordHash(), Hashes.sha256(password)));
    }

    boolean checkOtp(String userId, String otp) {
        SyntheticAccount account = byUserId.get(userId);
        return account != null && MessageDigest.isEqual(account.otpHash(), Hashes.sha256(otp));
    }

    private void register(String username, String password, String otp) {
        SyntheticAccount account = new SyntheticAccount(username, Hashes.sha256(password), Hashes.sha256(otp));
        byUsername.put(username, account);
        byUserId.put(account.userId(), account);
    }

    record PasswordCheck(String userId, boolean verified) {}

    private record SyntheticAccount(String userId, byte[] passwordHash, byte[] otpHash) {}
}
