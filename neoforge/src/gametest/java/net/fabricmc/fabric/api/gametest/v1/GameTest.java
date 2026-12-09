package net.fabricmc.fabric.api.gametest.v1;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Test-only stand-in for Fabric's annotation, so the shared gametests in src/gametest compile on
 * NeoForge unchanged. DropStackerNeoForgeGameTests registers every method carrying it. It lives in
 * the gametest source set only and never ships in a jar.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface GameTest {}
