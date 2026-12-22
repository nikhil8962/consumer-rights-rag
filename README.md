# Consumer Rights RAG: Answer Quality Lab

Run: double-click `run.bat` (Windows) or `./run.sh` (Mac/Linux). Needs JDK 17+. Paste your OpenRouter key once; it is saved in `key.txt` (git-ignored).

Approach: paragraph chunking, BM25 retrieval, grounded prompt with citations, refusal when unsupported, LLM faithfulness judge, 7-question evaluation with tunable chunk size and top K.

Limits: keyword retrieval misses synonyms and Hindi/Hinglish; small hand-written corpus (summaries, not official text); an LLM judge can be wrong.

Next: embedding or hybrid retrieval, official documents, larger test set, Spring Boot + Angular port.

Model: `openrouter/free` by default; set `OPENROUTER_MODEL` to change it.

General information only, not legal advice.
