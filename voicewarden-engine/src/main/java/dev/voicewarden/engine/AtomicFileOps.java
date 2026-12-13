package dev.voicewarden.engine;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class AtomicFileOps {

    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }

    static final Mover DEFAULT_MOVER = Files::move;

    private AtomicFileOps() {
    }

    static void moveReplacing(Path source, Path target) throws IOException {
        moveReplacing(DEFAULT_MOVER, source, target);
    }

    static void moveReplacing(Mover mover, Path source, Path target) throws IOException {
        try {
            mover.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            mover.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void moveDirectory(Path source, Path target) throws IOException {
        moveDirectory(DEFAULT_MOVER, source, target);
    }

    static void moveDirectory(Mover mover, Path source, Path target) throws IOException {
        try {
            mover.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            mover.move(source, target);
        }
    }
}
