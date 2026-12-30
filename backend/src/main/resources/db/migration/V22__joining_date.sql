-- The day someone started work. NULL = not entered: their first day in the app is used instead.
ALTER TABLE employees ADD COLUMN joined_on DATE NULL;
