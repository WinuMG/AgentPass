package lk.agentpass.authn;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * What the sign-up page posts. The email is normalised as soon as the form is built, before validation, so
 * {@code " Kasun@Example.COM "} is accepted. Passwords are never trimmed or changed.
 *
 * @param email           the account's email address
 * @param password        12 to 128 characters; the upper limit stops very long inputs from making Argon2 slow
 * @param confirmPassword must equal {@code password}
 */
public record SignupForm(
        @NotBlank(message = "Enter your email address")
        @Email(message = "Enter a valid email address")
        @Size(max = 320, message = "Email address is too long")
        String email,

        @NotNull(message = "Choose a password")
        @Size(min = 12, max = 128, message = "Password must be 12 to 128 characters long")
        String password,

        String confirmPassword) {

    /** Normalises the email. */
    public SignupForm {
        email = EmailAddress.normalize(email);
    }

    boolean passwordsMatch() {
        return password != null && password.equals(confirmPassword);
    }

    /** Never prints the passwords. */
    @Override
    public String toString() {
        return "SignupForm[email=" + email + "]";
    }
}
