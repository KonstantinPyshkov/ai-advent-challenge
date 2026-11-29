package ru.pyshkov.huginn.mcp.pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Каталог выжимок на named volume. */
public final class VolumeFileStore implements FileStore {

    private final Path directory;

    public VolumeFileStore(Path directory) {
        this.directory = directory;
    }

    @Override
    public Path write(String name, byte[] data) throws IOException {
        Files.createDirectories(directory);
        Path target = directory.resolve(name);
        Files.write(target, data);
        return target;
    }
}
