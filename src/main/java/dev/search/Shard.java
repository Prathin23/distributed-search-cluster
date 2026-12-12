package dev.search;

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.QueryBuilder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import static dev.search.Protocol.*;

/** One durable Lucene index for a primary or replica. */
final class Shard implements AutoCloseable {
    private static final Sort ORDER = new Sort(SortField.FIELD_SCORE,
            new SortField("id", SortField.Type.STRING));
    private final StandardAnalyzer analyzer = new StandardAnalyzer();
    private final ReentrantLock batchLock = new ReentrantLock();
    private final Directory directory;
    private final IndexWriter writer;
    private final SearcherManager readers;

    Shard(Path path) throws IOException {
        directory = FSDirectory.open(path);
        writer = new IndexWriter(directory, new IndexWriterConfig(analyzer));
        readers = new SearcherManager(writer, null);
    }

    void upsert(List<Item> items) throws IOException {
        batchLock.lock();
        try {
            for (Item item : items) {
                Document doc = new Document();
                doc.add(new StringField("id", item.id(), Field.Store.YES));
                doc.add(new SortedDocValuesField("id", new BytesRef(item.id())));
                doc.add(new StoredField("source", item.source()));
                doc.add(new StoredField("title", item.title()));
                doc.add(new TextField("text", item.title() + " " + item.body(), Field.Store.NO));
                writer.updateDocument(new Term("id", item.id()), doc);
            }
            writer.commit();
            readers.maybeRefreshBlocking();
        } finally {
            batchLock.unlock();
        }
    }

    List<Hit> search(String text, int k) throws IOException {
        Query query = new QueryBuilder(analyzer).createBooleanQuery("text", text);
        if (query == null) return List.of();
        IndexSearcher searcher = readers.acquire();
        try {
            var matches = searcher.search(query, k, ORDER, true);
            var fields = searcher.storedFields();
            var hits = new ArrayList<Hit>();
            for (var match : matches.scoreDocs) {
                Document doc = fields.document(match.doc);
                hits.add(new Hit(doc.get("id"), doc.get("title"), doc.get("source"), match.score));
            }
            return hits;
        } finally {
            readers.release(searcher);
        }
    }

    int count() throws IOException {
        var searcher = readers.acquire();
        try {
            return searcher.getIndexReader().numDocs();
        } finally {
            readers.release(searcher);
        }
    }

    @Override public void close() throws IOException {
        try (directory; analyzer; writer; readers) {
            // Close in reverse dependency order, including on exceptional paths.
        }
    }
}
