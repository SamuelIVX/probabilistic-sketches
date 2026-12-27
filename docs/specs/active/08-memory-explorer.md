# Measured sketch explorer

Provide an offline, keyboard-accessible explorer in analysis using only Python's standard library to build a self-contained HTML page from docs/results/memory.csv. Include a README command. Group by problem (cardinality, membership, frequency, quantile), allow configuration selection and compare actual retained bytes against the correct exact oracle for the selected row. Show raw payload separately. Derive retained percentages directly rather than using ratio_vs_exact which measures payload. Display the item count, source, environment, and limits of comparison. No extrapolation, performance or accuracy inference. Do not change Java, the benchmark corpus, or publish a site.

Validate known families, positive integral measurements, payload no greater than retained, unique configurations, uniform item count and one exact baseline per task. Test all 12 rows, malformed inputs, safe serialization, and browser behavior on desktop and mobile. Generate on demand with no checked-in duplicate data. Revert by removing the generator, tests and documentation.

Sketch and configuration together identify a measurement. Bloom and Counting Bloom
share the same configuration string. Membership and cardinality share the exact
cardinality oracle. The memory view covers retained size only.
