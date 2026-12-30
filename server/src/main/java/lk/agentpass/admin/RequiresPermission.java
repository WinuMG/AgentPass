package lk.agentpass.admin;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import lk.agentpass.roles.Permission;

/**
 * What a person must be allowed to do to use this admin endpoint. {@link AdminGuard} refuses an endpoint that does not
 * say it, so a forgotten one stays closed.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresPermission {

    Permission value();
}
