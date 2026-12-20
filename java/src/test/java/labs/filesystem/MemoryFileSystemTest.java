package labs.filesystem;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class MemoryFileSystemTest {

    private static final byte[] HI = "hi".getBytes();

    private static void assertBytes(byte[] expected, byte[] actual) {
        assertArrayEquals(expected, actual);
    }

    // ---- construction / root ----

    @Test
    void rootExistsAtConstruction() {
        var fs = new MemoryFileSystem();
        assertEquals(List.of(), fs.list("/"));
        // root is a directory: children may be created under it
        fs.mkdir("/docs");
        assertEquals(List.of("docs"), fs.list("/"));
    }

    // ---- worked example (page steps 1-4) ----

    @Test
    void workedExampleEndToEnd() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/docs");
        fs.write("/docs/a.txt", HI);
        fs.mkdir("/docs/img");
        assertEquals(List.of("a.txt", "img"), fs.list("/docs"));
        // step 2: no implicit mkdir -p
        assertThrows(IllegalStateException.class, () -> fs.write("/x/y.txt", HI));
        // step 3: atomic subtree move
        fs.move("/docs", "/archive");
        assertEquals(List.of("archive"), fs.list("/"));
        assertBytes(HI, fs.read("/archive/a.txt"));
        assertThrows(IllegalStateException.class, () -> fs.read("/docs/a.txt"));
        // step 4: cannot move into own descendant
        assertThrows(IllegalArgumentException.class, () -> fs.move("/archive", "/archive/img/old"));
        // tree intact after the rejected move
        assertEquals(List.of("archive"), fs.list("/"));
        assertEquals(List.of("a.txt", "img"), fs.list("/archive"));
        assertBytes(HI, fs.read("/archive/a.txt"));
    }

    // ---- path validation (rule 1) ----

    @Test
    void pathMustStartWithSlash() {
        var fs = new MemoryFileSystem();
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir("docs"));
        assertThrows(IllegalArgumentException.class, () -> fs.write("docs/f", HI));
        assertThrows(IllegalArgumentException.class, () -> fs.read("docs/f"));
        assertThrows(IllegalArgumentException.class, () -> fs.list("docs"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("docs", "/docs"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/docs", "docs"));
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir(""));
        assertThrows(IllegalArgumentException.class, () -> fs.write("", HI));
        // valid absolute path is accepted
        fs.mkdir("/docs");
        fs.write("/docs/f", HI);
        assertBytes(HI, fs.read("/docs/f"));
    }

    @Test
    void dotComponentsRejected() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir("/a/."));
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir("/a/.."));
        assertThrows(IllegalArgumentException.class, () -> fs.write("/a/./f", HI));
        assertThrows(IllegalArgumentException.class, () -> fs.write("/a/../f", HI));
        assertThrows(IllegalArgumentException.class, () -> fs.read("/a/../f"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/a", "/a/../b"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/a/.", "/b"));
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir("/a/b/.."));
    }

    @Test
    void nulCharacterRejected() {
        var fs = new MemoryFileSystem();
        assertThrows(IllegalArgumentException.class, () -> fs.mkdir("/a\u0000b"));
        assertThrows(IllegalArgumentException.class, () -> fs.write("/a\u0000b/f", HI));
        assertThrows(IllegalArgumentException.class, () -> fs.read("/a\u0000b"));
        assertThrows(IllegalArgumentException.class, () -> fs.list("/a\u0000b"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/a\u0000b", "/c"));
    }

    @Test
    void repeatedAndTrailingSlashesNormalised() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.mkdir("/a//b/");
        fs.write("/a/b/f", HI);
        assertEquals(List.of("b"), fs.list("/a"));
        assertEquals(List.of("f"), fs.list("/a//b//"));
        assertBytes(HI, fs.read("/a///b//f"));
        // normalised identity: same logical path, no duplicate nodes
        assertEquals(1, fs.list("/a").size());
        // a move expressed with messy slashes is still a no-op against itself
        fs.move("/a//", "/a/");
        assertBytes(HI, fs.read("/a/b/f"));
    }

    // ---- parent rules (rule 2) ----

    @Test
    void missingParentRejected() {
        var fs = new MemoryFileSystem();
        assertThrows(IllegalStateException.class, () -> fs.write("/x/y.txt", HI));
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/x/y"));
        assertThrows(IllegalStateException.class, () -> fs.move("/nope", "/x"));
        // grandparent exists but direct parent does not
        fs.mkdir("/a");
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/a/b/c"));
        assertThrows(IllegalStateException.class, () -> fs.write("/a/b/c/f", HI));
    }

    @Test
    void parentMustBeDirectory() {
        var fs = new MemoryFileSystem();
        fs.write("/f", HI); // /f is a file, not a directory
        assertThrows(IllegalStateException.class, () -> fs.write("/f/file", HI));
        assertThrows(IllegalStateException.class, () -> fs.write("/f/file/child", HI));
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/f/sub"));
        assertThrows(IllegalStateException.class, () -> fs.list("/f"));
        assertThrows(IllegalStateException.class, () -> fs.move("/f", "/f/sub"));
    }

    // ---- mkdir / write / read semantics (rules 3, 4) ----

    @Test
    void mkdirOnExistingPathRejected() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/a"));
        fs.mkdir("/a/b");
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/a/b"));
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/"));
        // file name cannot become a directory either
        fs.write("/a/file", HI);
        assertThrows(IllegalStateException.class, () -> fs.mkdir("/a/file"));
    }

    @Test
    void writeReplacesExistingFile() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.write("/a/f", new byte[]{1, 2});
        fs.write("/a/f", new byte[]{3});
        assertBytes(new byte[]{3}, fs.read("/a/f"));
        assertEquals(List.of("f"), fs.list("/a"));
        // write with empty array works and is readable
        fs.write("/a/f", new byte[0]);
        assertBytes(new byte[0], fs.read("/a/f"));
    }

    @Test
    void writeToDirectoryRejected() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        assertThrows(IllegalStateException.class, () -> fs.write("/a", HI));
        fs.write("/a/f", HI);
        assertThrows(IllegalStateException.class, () -> fs.write("/a/f/x", HI));
    }

    @Test
    void readMissingOrDirectoryRejected() {
        var fs = new MemoryFileSystem();
        assertThrows(IllegalStateException.class, () -> fs.read("/nope"));
        assertThrows(IllegalStateException.class, () -> fs.read("/nope/deeper"));
        fs.mkdir("/a");
        assertThrows(IllegalStateException.class, () -> fs.read("/a"));
        fs.write("/a/f", HI);
        assertBytes(HI, fs.read("/a/f"));
    }

    @Test
    void writeCopiesInputArray() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        byte[] data = {1, 2, 3};
        fs.write("/a/f", data);
        data[0] = 9;
        data[1] = 9;
        assertBytes(new byte[]{1, 2, 3}, fs.read("/a/f"));
    }

    @Test
    void readCopiesStoredArray() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.write("/a/f", new byte[]{1, 2, 3});
        byte[] returned = fs.read("/a/f");
        returned[0] = 9;
        assertBytes(new byte[]{1, 2, 3}, fs.read("/a/f"));
        // a second read is an independent copy
        assertNotSame(fs.read("/a/f"), fs.read("/a/f"));
    }

    // ---- list (rule 5) ----

    @Test
    void listReturnsSortedDirectChildNamesOnly() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/docs");
        fs.write("/docs/z.txt", HI);
        fs.write("/docs/a.txt", HI);
        fs.write("/docs/m.txt", HI);
        fs.mkdir("/docs/img");
        fs.mkdir("/docs/Alpha");
        assertEquals(List.of("Alpha", "a.txt", "img", "m.txt", "z.txt"), fs.list("/docs"));
        // names only, not paths
        for (String name : fs.list("/docs")) {
            assertFalse(name.contains("/"), name);
        }
        // deeper children do not leak into the parent listing
        fs.mkdir("/docs/img/deep");
        assertEquals(List.of("Alpha", "a.txt", "img", "m.txt", "z.txt"), fs.list("/docs"));
        assertEquals(List.of("deep"), fs.list("/docs/img"));
    }

    @Test
    void listMissingPathOrFileRejected() {
        var fs = new MemoryFileSystem();
        assertThrows(IllegalStateException.class, () -> fs.list("/missing"));
        fs.mkdir("/a");
        fs.write("/a/f", HI);
        assertThrows(IllegalStateException.class, () -> fs.list("/a/f"));
        assertEquals(List.of("f"), fs.list("/a"));
    }

    // ---- move (rule 6) ----

    @Test
    void moveFileBetweenDirectories() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.mkdir("/b");
        fs.write("/a/f", HI);
        fs.move("/a/f", "/b/f");
        assertThrows(IllegalStateException.class, () -> fs.read("/a/f"));
        assertBytes(HI, fs.read("/b/f"));
        assertEquals(List.of(), fs.list("/a"));
        assertEquals(List.of("f"), fs.list("/b"));
    }

    @Test
    void moveSubtreePreservesAllDescendants() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/docs");
        fs.write("/docs/a.txt", HI);
        fs.mkdir("/docs/img");
        fs.write("/docs/img/p.png", new byte[]{7});
        fs.mkdir("/docs/img/sub");
        fs.write("/docs/img/sub/deep.bin", new byte[]{8, 9});
        fs.write("/docs/root.txt", HI);
        fs.move("/docs", "/archive");
        // old paths gone
        assertThrows(IllegalStateException.class, () -> fs.read("/docs/a.txt"));
        assertThrows(IllegalStateException.class, () -> fs.list("/docs"));
        // new paths present with content
        assertBytes(HI, fs.read("/archive/a.txt"));
        assertBytes(new byte[]{7}, fs.read("/archive/img/p.png"));
        assertBytes(new byte[]{8, 9}, fs.read("/archive/img/sub/deep.bin"));
        assertBytes(HI, fs.read("/archive/root.txt"));
        assertEquals(List.of("archive"), fs.list("/"));
        assertEquals(List.of("a.txt", "img", "root.txt"), fs.list("/archive"));
        assertEquals(List.of("p.png", "sub"), fs.list("/archive/img"));
        assertEquals(List.of("deep.bin"), fs.list("/archive/img/sub"));
    }

    @Test
    void moveRootRejected() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        assertThrows(IllegalArgumentException.class, () -> fs.move("/", "/b"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/", "/"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/", "/a"));
        assertEquals(List.of("a"), fs.list("/"));
    }

    @Test
    void moveIntoOwnDescendantRejected() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.mkdir("/a/b");
        fs.write("/a/b/f", HI);
        // /a/b exists: the existing-destination rule fires before the cycle rule
        assertThrows(IllegalStateException.class, () -> fs.move("/a", "/a/b"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/a", "/a/b/c"));
        assertThrows(IllegalArgumentException.class, () -> fs.move("/a/b", "/a/b/child"));
        // tree intact after rejected moves
        assertEquals(List.of("b"), fs.list("/a"));
        assertBytes(HI, fs.read("/a/b/f"));
        assertThrows(IllegalStateException.class, () -> fs.read("/a/b/f/x"));
    }

    @Test
    void moveValidationErrors() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.write("/a/f", HI);
        // missing source
        assertThrows(IllegalStateException.class, () -> fs.move("/nope", "/x"));
        // existing destination
        fs.mkdir("/b");
        assertThrows(IllegalStateException.class, () -> fs.move("/a", "/b"));
        // missing destination parent
        assertThrows(IllegalStateException.class, () -> fs.move("/a", "/nope/x"));
        // destination parent is a file (and not a descendant of the source)
        fs.write("/g", HI);
        assertThrows(IllegalStateException.class, () -> fs.move("/a", "/g/x"));
        // tree intact: nothing moved
        assertEquals(List.of("a", "b", "g"), fs.list("/"));
        assertBytes(HI, fs.read("/a/f"));
    }

    @Test
    void moveToItselfIsNoOp() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.write("/a/f", HI);
        fs.move("/a", "/a");
        fs.move("/a/", "/a//");
        assertEquals(List.of("a"), fs.list("/"));
        assertEquals(List.of("f"), fs.list("/a"));
        assertBytes(HI, fs.read("/a/f"));
    }

    @Test
    void movePrefixIsNotSiblingPrefix() {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        fs.write("/a/f", HI);
        fs.mkdir("/ab");
        fs.write("/ab/g", HI);
        fs.move("/a", "/c");
        // /ab untouched, /c holds the moved subtree
        assertEquals(List.of("ab", "c"), fs.list("/"));
        assertBytes(HI, fs.read("/ab/g"));
        assertBytes(HI, fs.read("/c/f"));
        assertThrows(IllegalStateException.class, () -> fs.read("/a/f"));
    }

    // ---- thread safety (rule 7) ----

    @Test
    void concurrentReaderSeesWholeTreeBeforeOrAfterMove() throws Exception {
        var fs = new MemoryFileSystem();
        fs.mkdir("/docs");
        fs.write("/docs/a.txt", HI);

        var started = new CountDownLatch(1);
        var moverDone = new CountDownLatch(1);
        var mover = new Thread(() -> {
            try {
                started.await(5, TimeUnit.SECONDS);
                fs.move("/docs", "/archive");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                moverDone.countDown();
            }
        }, "mover");
        mover.start();
        started.countDown();

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (moverDone.getCount() > 0 && System.nanoTime() < deadline) {
            // every listing is a complete tree: exactly one of the two states
            List<String> top = fs.list("/");
            assertTrue(top.equals(List.of("docs")) || top.equals(List.of("archive")),
                    "torn listing: " + top);
            // every read is either the pre-move content or a missing path
            try {
                assertBytes(HI, fs.read("/docs/a.txt"));
            } catch (IllegalStateException expectedAfterMove) {
                // /docs already gone: consistent with the move having happened
            }
        }
        mover.join(5000);
        assertEquals(0L, moverDone.getCount());
        // final state: whole tree after the move
        assertEquals(List.of("archive"), fs.list("/"));
        assertBytes(HI, fs.read("/archive/a.txt"));
        assertThrows(IllegalStateException.class, () -> fs.read("/docs/a.txt"));
    }

    @Test
    void concurrentWritersToDistinctPathsDoNotLoseData() throws Exception {
        var fs = new MemoryFileSystem();
        fs.mkdir("/a");
        int threads = 4;
        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);
        var done = new CountDownLatch(threads);
        var failures = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        for (int i = 0; i < threads; i++) {
            final int id = i;
            new Thread(() -> {
                try {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    for (int k = 0; k < 50; k++) {
                        fs.write("/a/f" + id, new byte[]{(byte) id});
                    }
                } catch (Throwable t) {
                    failures.add(t);
                } finally {
                    done.countDown();
                }
            }, "writer-" + i).start();
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertTrue(failures.isEmpty(), String.valueOf(failures));
        for (int i = 0; i < threads; i++) {
            assertBytes(new byte[]{(byte) i}, fs.read("/a/f" + i));
        }
        assertEquals(List.of("f0", "f1", "f2", "f3"), fs.list("/a"));
    }
}