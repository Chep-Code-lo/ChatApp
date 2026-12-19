package com.example.chatapp.media.controller;

import com.example.chatapp.media.controller.MediaController.Slice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class RangeTest {
    @Test
    void suffixOpenEndedAndOvershoot() {
        assertThat(Slice.parse(null, 100)).isEqualTo(new Slice(0, 99));
        assertThat(Slice.parse("bytes=0-0", 100)).isEqualTo(new Slice(0, 0));
        assertThat(Slice.parse("bytes=2-", 100)).isEqualTo(new Slice(2, 99));
        assertThat(Slice.parse("bytes=-10", 100)).isEqualTo(new Slice(90, 99));
        assertThat(Slice.parse("bytes=4-100", 100)).isEqualTo(new Slice(4, 99));
        assertThat(Slice.parse("bytes=-101", 100)).isEqualTo(new Slice(0, 99));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bytes=-0","bytes=100-","bytes=5-4","bytes=-","bytes=0-2,5-6",
            "bytes=a-7","bytes=0-999999999999999999999","other=2-4"})
    void invalid(String header) {
        assertThatIllegalArgumentException().isThrownBy(() -> Slice.parse(header, 100));
    }
}
