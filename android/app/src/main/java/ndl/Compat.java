package ndl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/** Library calls the NDL engine makes that older Androids do not have. The build sends the calls here. */
public final class Compat {
    public static Path path(String first, String... more) { return Paths.get(first, more); }

    /** Like Files.readString, this fails when the file is not UTF-8. */
    public static String readString(Path p) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(p))).toString();
    }

    public static Path writeString(Path p, CharSequence s, OpenOption... how) throws IOException {
        return Files.write(p, s.toString().getBytes(StandardCharsets.UTF_8), how);
    }

    @SuppressWarnings("unchecked")
    public static <T> List<T> toList(Stream<T> s) {
        return (List<T>) Collections.unmodifiableList(new ArrayList<>(Arrays.asList(s.toArray())));
    }

    private Compat() {}
}
