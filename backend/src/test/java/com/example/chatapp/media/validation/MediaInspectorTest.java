package com.example.chatapp.media.validation;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile.Kind;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MediaInspectorTest {
    private final MediaTools tools = mock(MediaTools.class);
    private final MediaInspector inspector = new MediaInspector(tools, new JsonMapper());
    @TempDir Path root;

    @Test
    void aacMustHaveVoiceKindAndCannotUnderstateDuration() throws Exception {
        var file = Files.write(root.resolve("fake.txt"), "____ftypM4A ".getBytes());
        when(tools.inspect(file, "mov")).thenReturn("""
                {"streams":[{"codec_type":"audio","codec_name":"aac","sample_rate":"48000","duration":"300.00001"}],
                 "format":{"duration":"1.0"}}
                """.getBytes());
        assertThatThrownBy(() -> inspector.inspect(file, Kind.VOICE, 1L)).isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code","VOICE_TOO_LONG");
        assertThatThrownBy(() -> inspector.inspect(file, null, null)).isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code","UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void oggFallbackOnlyForVerifiedAudio() throws Exception {
        var file = Files.writeString(root.resolve("a.ogg"), "OggS");
        when(tools.inspect(file, "ogg")).thenReturn("""
                {"streams":[{"codec_type":"audio","codec_name":"opus","sample_rate":"48000"}]}
                """.getBytes(), """
                {"streams":[{"codec_type":"video","codec_name":"theora"}]}
                """.getBytes());
        assertThat(inspector.inspect(file,Kind.VOICE,300000L).duration()).isEqualTo(300000);
        assertThatThrownBy(() -> inspector.inspect(file,Kind.VOICE,100L)).isInstanceOf(ApiException.class);
    }

    @Test
    void pdfNeedsHeaderVersionAndTrailer() throws Exception {
        var path = Files.writeString(root.resolve("document.pdf"), "%PDF-1.7\nwrong");
        assertThatThrownBy(() -> inspector.inspect(path, Kind.FILE, null)).isInstanceOf(ApiException.class);
        Files.writeString(path, "%PDF-1.7\n1 0 obj\n<<>>\nendobj\nxref\n0 1\n0000000000 65535 f \n"
                + "trailer\n<< /Size 1 >>\nstartxref\n29\n%%EOF\n");
        assertThat(inspector.inspect(path, Kind.FILE, null).mime()).isEqualTo("application/pdf");
        verifyNoInteractions(tools);
    }

    @Test
    void disguisedFilesAndMalformedZipAreRejectedBeforeProbe() throws Exception {
        var file = Files.write(root.resolve("photo.jpg"), new byte[]{80,75,3,4,5,6});
        assertThatThrownBy(() -> inspector.inspect(file,Kind.IMAGE,null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> inspector.inspect(file,Kind.FILE,null)).isInstanceOf(ApiException.class);
        verifyNoInteractions(tools);
    }
}
