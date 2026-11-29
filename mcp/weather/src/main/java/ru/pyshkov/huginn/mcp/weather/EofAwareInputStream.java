package ru.pyshkov.huginn.mcp.weather;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;

/**
 * Поток stdin с сигналом об EOF: когда клиент закрывает пайп, сервер
 * завершает работу, а не висит до принудительной остановки контейнера.
 */
final class EofAwareInputStream extends FilterInputStream {

    private final CountDownLatch eof;

    EofAwareInputStream(InputStream in, CountDownLatch eof) {
        super(in);
        this.eof = eof;
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        if (value == -1) {
            eof.countDown();
        }
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int read = super.read(buffer, offset, length);
        if (read == -1) {
            eof.countDown();
        }
        return read;
    }
}
