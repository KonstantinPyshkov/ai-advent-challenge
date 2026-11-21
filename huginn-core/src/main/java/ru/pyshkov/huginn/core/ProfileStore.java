package ru.pyshkov.huginn.core;

import java.util.List;
import java.util.Optional;

public interface ProfileStore {
    List<UserProfile> list();
    Optional<UserProfile> find(String id);
    Optional<UserProfile> active();
    UserProfile save(UserProfile profile);
    void activate(String id);
    void delete(String id);
}
