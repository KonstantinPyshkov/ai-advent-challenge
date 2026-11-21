package ru.pyshkov.huginn.web;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.core.ProfileStore;
import ru.pyshkov.huginn.core.UserProfile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/profiles")
public class ProfileController {

    private final ProfileStore profiles;

    public ProfileController(ProfileStore profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    public Map<String, Object> list() {
        List<UserProfile> items = profiles.list();
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("profiles", items);
        result.put("active", profiles.active().orElse(null));
        return result;
    }

    @PostMapping
    public UserProfile save(@RequestBody UserProfile profile) {
        if (profile.name() == null || profile.name().isBlank()) {
            throw new IllegalArgumentException("Имя профиля обязательно");
        }
        return profiles.save(profile);
    }

    @PostMapping("/{id}/activate")
    public void activate(@PathVariable String id) {
        profiles.activate(id);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable String id) {
        profiles.delete(id);
    }
}
