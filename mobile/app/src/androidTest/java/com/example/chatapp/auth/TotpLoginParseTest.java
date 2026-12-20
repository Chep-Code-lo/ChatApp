package com.example.chatapp.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class TotpLoginParseTest {
    @Test
    public void parsesTwoFactorRequiredAndInvalidTotpCode() {
        LoginApi.Result required = LoginApi.parse(403,
                "{\"error\":{\"code\":\"TWO_FACTOR_REQUIRED\",\"message\":\"2FA\"}}", null);
        assertNull(required.session);
        assertEquals(LoginApi.Error.TWO_FACTOR_REQUIRED, required.error);

        LoginApi.Result invalid = LoginApi.parse(401,
                "{\"error\":{\"code\":\"INVALID_TOTP_CODE\",\"message\":\"Invalid\"}}", null);
        assertNull(invalid.session);
        assertEquals(LoginApi.Error.INVALID_TOTP_CODE, invalid.error);
    }

    @Test
    public void includesTotpCodeOnlyWhenProvided() throws Exception {
        String withoutCode = LoginApi.request("0901234567", "Pass1234");
        assertFalse(withoutCode.contains("totpCode"));

        String withCode = LoginApi.request("0901234567", "Pass1234", " 123456 ");
        assertTrue(withCode.contains("\"totpCode\":\"123456\""));
    }
}
