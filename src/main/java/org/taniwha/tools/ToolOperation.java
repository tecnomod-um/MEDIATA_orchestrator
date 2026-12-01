package org.taniwha.tools;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ToolOperation {
    String name();
    String description();
    Effect effect() default Effect.READ_ONLY;
    Permission permission() default Permission.AUTHENTICATED;
    int version() default 1;
    Execution execution() default Execution.SYNCHRONOUS;
    boolean cancellationSupported() default false;
    Capability capability() default Capability.CORE;

    enum Capability { CORE, RDF_BUILDER, FHIR, SNOMED }

    enum Execution { SYNCHRONOUS, OPTIONAL_JOB }

    enum Effect { READ_ONLY, COMPUTE, START_PROCESSING, WRITE }
    enum Permission { AUTHENTICATED, NODE_ACCESS, PROJECT_ACCESS, ADMIN }
}
