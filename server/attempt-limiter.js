function createAttemptLimiter({ maxFailures = 5, lockMs = 60000, now = Date.now } = {}) {
  const attempts = new Map();

  return {
    remaining(key) {
      const entry = attempts.get(key);
      if (!entry) return 0;
      if (entry.lockedUntil === 0) return 0;
      const remaining = entry.lockedUntil - now();
      if (remaining > 0) return remaining;
      attempts.delete(key);
      return 0;
    },
    recordFailure(key) {
      const current = attempts.get(key);
      const entry = current && current.lockedUntil <= now() ? current : { failures: 0, lockedUntil: 0 };
      entry.failures++;
      if (entry.failures >= maxFailures) {
        entry.failures = 0;
        entry.lockedUntil = now() + lockMs;
      }
      attempts.set(key, entry);
      return Math.max(0, entry.lockedUntil - now());
    },
    forgive(key) {
      attempts.delete(key);
    },
  };
}

module.exports = { createAttemptLimiter };
