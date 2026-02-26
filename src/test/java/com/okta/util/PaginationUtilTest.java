package com.okta.util;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class PaginationUtilTest {

    @Test
    public void extractAfterFromLink_returnsNextCursor_whenNextPresent() {
        List<String> header = List.of("<https://sivajioieciam.oktapreview.com/api/v1/users?limit=200>; rel=\"self\", <https://sivajioieciam.oktapreview.com/api/v1/users?after=100ulctjrxcZJpFzYf1d7&limit=200>; rel=\"next\"");

        Optional<String> result = PaginationUtil.extractAfterFromLink(header);

        assertEquals(Optional.of("100ulctjrxcZJpFzYf1d7"), result);
    }
}
