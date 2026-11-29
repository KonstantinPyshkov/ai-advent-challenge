package ru.pyshkov.huginn.mcp.pipeline;

import java.io.IOException;
import java.nio.file.Path;

/** Куда шаг 3 пишет готовую выжимку. */
public interface FileStore {

    Path write(String name, byte[] data) throws IOException;
}
