package com.aetherchests.api.model;

import org.bukkit.Particle;

/**
 * Immutable particle effect definition attached to a chest profile.
 */
public record ParticleSpec(Particle particle, int count, double offset) {
}
