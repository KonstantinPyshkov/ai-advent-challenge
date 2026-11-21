package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.store.SqliteProfileStore;
import ru.pyshkov.huginn.core.UserProfile;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ProfileServiceSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-profile-", ".db");
        try {
            SqliteProfileStore store = new SqliteProfileStore(db.toString());
            ProfileService service = new ProfileService(store);

            UserProfile base = service.active();
            require(base.active(), "default profile active");
            require(service.block().contains("Профиль пользователя"), "profile block");

            service.observe("Меня зовут Иван, отвечай кратко и без кода, на ты, без эмодзи, предпочитаю короткие ответы");
            UserProfile updated = service.active();
            require("иван".equals(updated.name()), "name updated");
            require(updated.constraints().contains("без эмодзи"), "constraint updated");
            require(updated.preferences().contains("короткие ответы"), "preference updated");
            require("concise".equals(updated.style()), "style updated");
            require("no_code".equals(updated.format()), "format updated");
            require("informal".equals(updated.tone()), "tone updated");

            UserProfile second = store.save(new UserProfile(
                    null, "Профиль 2", "detailed", "code", "formal",
                    "", "", true, true, null, null));
            require(store.list().size() == 2, "two profiles");
            require(store.active().orElseThrow().id().equals(second.id()), "second active");
            require(!store.find(updated.id()).orElseThrow().active(), "first inactive");
            System.out.println("ProfileServiceSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
