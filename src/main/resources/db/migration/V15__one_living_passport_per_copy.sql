-- Day 24: a saved answer is erased, somebody asks the same question again, and the same answer is saved in the same
-- place. That is a new copy and needs a new passport; the old one stays as the proof that the first copy was erased.
-- The old rule (one passport per place, for ever) made the shop's chat fail for a living customer.
drop index data_passport_copy_per_subject;
create unique index data_passport_living_copy on data_passport (subject_id, store, locator) where status = 'LIVE';
