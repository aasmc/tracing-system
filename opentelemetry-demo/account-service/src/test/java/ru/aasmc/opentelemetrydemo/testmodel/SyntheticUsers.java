package ru.aasmc.opentelemetrydemo.testmodel;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class SyntheticUsers {

    private final List<SyntheticUser> users;

    public SyntheticUsers() {
        List<SyntheticUser> generated = new ArrayList<>();
        for (int index = 0; index < 50; index++) {
            String suffix = String.format(Locale.ROOT, "%03d", index);
            generated.add(new SyntheticUser(
                    "user-" + suffix, "demo-password-" + suffix, String.format(Locale.ROOT, "%06d", index)));
        }
        users = List.copyOf(generated);
    }

    public List<SyntheticUser> users() {
        return users;
    }

    public SyntheticUser existingScenario() {
        return new SyntheticUser("u-42", "secret", "123456");
    }

    public record SyntheticUser(String username, String password, String otp) {}
}
