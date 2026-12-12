# Corpus and provenance

The benchmark uses two public, fixed text archives. The repository includes original demo data only. The full loader downloads the archives into `data/downloads/`, checks the digests below, and streams entries without unpacking them to disk.

| Target | Wikipedia-derived abstracts | Stack Overflow posts | Stored documents including replicas |
| --- | ---: | ---: | ---: |
| 100,000 | 84,000 | 16,000 | 200,000 |
| 500,000 | 484,000 | 16,000 | 1,000,000 |

## DBpedia

[DBpedia 14](https://huggingface.co/datasets/fancyzhx/dbpedia_14) contains titles and short abstracts derived from Wikipedia. The loader reads the [fast.ai-hosted CSV archive](https://s3.amazonaws.com/fast-ai-nlp/dbpedia_csv.tgz) and takes the first roughly equal number of training rows from each of the 14 categories. This avoids overrepresenting the first few categories in the sorted file. IDs use the one-based training row number.

Credit goes to Wikipedia contributors, DBpedia and Xiang Zhang, Junbo Zhao and Yann LeCun, *Character-level Convolutional Networks for Text Classification* (2015). See the archive's `dbpedia_csv/readme.txt` for dataset attribution and licensing information.

SHA-256 of `wiki.tgz`

```text
42db5221ddedddb673a4cabcc5f3a7d869714c878bcfe4ba94b29d14aa38e417
```

## Stack Overflow

The [TensorFlow text tutorial](https://www.tensorflow.org/tutorials/load_data/text) provides a [16,000-post sample](https://storage.googleapis.com/download.tensorflow.org/data/stack_overflow_16k.tar.gz) from Stack Overflow contributors. Both train and test files are used for retrieval. The published sample obscures programming language names with the token BLANK. It contains post bodies, so the loader uses the first 100 whitespace-normalized characters as a display title. IDs use each archive path. No model is trained or evaluated here.

SHA-256 of `stack.tar.gz`

```text
aace2b76a59fe70dc336d3524d33e52ce92314483ec01da1cd8d2a1c2a8126da
```

Consult the original source terms and [Stack Overflow attribution guidance](https://stackoverflow.com/help/licensing) before redistributing any corpus content. The sample does not include full per-post attribution. Keep the downloads and generated indexes local.
