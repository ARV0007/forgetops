-- Day 4: Qdrant snapshots are backups too, and they outlive the collection they came from.
insert into data_store (name, kind, erasure_method, description) values
    ('backups.qdrant', 'backup', 'DELETE',
     'Qdrant collection snapshots. Dropping a collection does NOT delete them; they must be deleted first');
