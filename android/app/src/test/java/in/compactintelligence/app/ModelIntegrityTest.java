package in.compactintelligence.app;
import org.junit.Test;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.assertThrows;
public class ModelIntegrityTest {
    private static final String SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    @Test public void acceptsExactFile() throws Exception {
        File f = File.createTempFile("model", ".gguf");
        try { Files.write(f.toPath(), "abc".getBytes(StandardCharsets.UTF_8)); ModelIntegrity.verify(f,SHA,3); }
        finally { f.delete(); }
    }
    @Test public void rejectsCorruptionAndWrongSize() throws Exception {
        File f = File.createTempFile("model", ".gguf");
        try {
            Files.write(f.toPath(), "abd".getBytes(StandardCharsets.UTF_8));
            assertThrows(java.io.IOException.class, () -> ModelIntegrity.verify(f,SHA,3));
            assertThrows(java.io.IOException.class, () -> ModelIntegrity.verify(f,null,4));
            assertThrows(java.io.IOException.class, () -> ModelIntegrity.verify(f,"invalid",3));
        } finally { f.delete(); }
    }
}
