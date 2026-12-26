# GENETIC SELECTION

An isolated layer over the persona network: it evolves three genes - the vital personas, the moderator and the division of the request into subtasks - one generation per turn of a conversation with the same persona pool. The best stored genomes are crossed over and the child is mutated with the configured probability, then run; afterwards it is scored on the collective response length (the success and failure KPI), with the message count and the tokens stored beside it in knowledge_network_genomes. tactical.evolve.enabled turns it off, mutation is 1 to 100, vital-min and vital-max bound the vital list, and target-chars with success-at decide what counts as a success.

2 calls. Every address is relative to `http://localhost:8080` unless the command names another host.

| Method | Path | Arguments | What it does |
| --- | --- | --- | --- |
| GET | `/api/network/genomes` | fingerprint, limit | The layer itself: its settings and every genome it stored, best score first. fingerprint narrows the answer to one persona pool |
| GET | `/api/network/genomes (one pool)` | fingerprint | One persona pool only, which is the population the layer evolves for those personas |

## The same calls as curl

```bash
# GET /api/network/genomes
curl -s "http://localhost:8080/api/network/genomes"

# GET /api/network/genomes (one pool)
curl -s "http://localhost:8080/api/network/genomes?fingerprint=marine-biologist,systems-architect&limit=10"
```

Back to the [reference index](../README.md).
