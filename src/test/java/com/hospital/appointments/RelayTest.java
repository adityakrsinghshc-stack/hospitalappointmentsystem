package com.hospital.appointments;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class RelayTest {
    @Test void rejectsInvalidSecretsAndTargets() {
        var mapper = new ObjectMapper();
        String key = "s".repeat(64);
        String url = "https://script.google.com/macros/s/test/exec";
        var relay = new GoogleRelay(mapper,"google",url,key,false);
        assertThat(relay.authorized(key)).isTrue();
        assertThat(relay.authorized(null)).isFalse();
        assertThat(relay.authorized("wrong")).isFalse();
        assertThat(new GoogleRelay(mapper,"demo","",key,true).authorized(key)).isFalse();
        assertThatThrownBy(() -> new GoogleRelay(mapper,"google",url,key,true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new GoogleRelay(mapper,"google","https://example.org",key,false)).isInstanceOf(IllegalStateException.class);
    }
}
