#ifndef BINDGEN_FIXTURE_API_H
#define BINDGEN_FIXTURE_API_H

typedef struct isl_fixture isl_fixture;
typedef struct isl_empty isl_empty;
typedef struct isl_ctx isl_ctx;

typedef enum {
	isl_stat_error = -1,
	isl_stat_ok = 0
} isl_stat;

typedef enum {
	isl_bool_error = -1,
	isl_bool_false = 0,
	isl_bool_true = 1
} isl_bool;

typedef int isl_size;

enum isl_fixture_mode {
	isl_fixture_mode_first = 0,
	isl_fixture_mode_second = 2
};

enum isl_fixture_kind {
	isl_fixture_kind_error = -1,
	isl_fixture_kind_first = 0,
	isl_fixture_kind_second = 1
};

/** A callback invoked for every fixture value. */
typedef isl_stat (*isl_fixture_callback)(__isl_keep isl_fixture *value, void *user);

/** Construct a fixture from a textual description. */
__isl_constructor __isl_give isl_fixture *isl_fixture_read_from_str(
	__isl_keep isl_ctx *ctx, const char *text);

/** Visit each value without transferring ownership. */
__isl_export isl_stat isl_fixture_foreach(__isl_keep isl_fixture *fixture,
	isl_fixture_callback callback, void *user);

/** Install a callback that remains reachable from the returned object. */
__isl_export __isl_give isl_fixture *isl_ast_build_set_fixture(
	__isl_take isl_fixture *fixture, isl_fixture_callback callback, void *user);

__isl_export __isl_give isl_fixture *isl_fixture_coalesce(__isl_take isl_fixture *fixture);

__isl_export __isl_give isl_fixture *isl_fixture_copy(__isl_keep isl_fixture *fixture);
__isl_export void isl_fixture_free(__isl_take isl_fixture *fixture);
__isl_export isl_ctx *isl_fixture_get_ctx(__isl_keep isl_fixture *fixture);
__isl_export int isl_fixture_get_value(__isl_keep isl_fixture *fixture);
__isl_export int isl_fixture_value(__isl_keep isl_fixture *fixture);
__isl_export isl_bool isl_fixture_is_valid(__isl_keep isl_fixture *fixture);
__isl_export isl_stat isl_fixture_check(__isl_keep isl_fixture *fixture);
__isl_export isl_size isl_fixture_size(__isl_keep isl_fixture *fixture);
__isl_export enum isl_fixture_kind isl_fixture_get_kind(__isl_keep isl_fixture *fixture);
__isl_export unsigned isl_fixture_get_hash(__isl_keep isl_fixture *fixture);
__isl_export char *isl_fixture_to_str(__isl_keep isl_fixture *fixture);

__isl_export void isl_empty_free(__isl_take isl_empty *empty);

/* Corner cases of the callback mapping. */

/* A callback without a trailing user pointer cannot reach a Scala closure. */
typedef isl_stat (*isl_fixture_plain_callback)(__isl_keep isl_fixture *value);
__isl_export isl_stat isl_fixture_foreach_plain(__isl_keep isl_fixture *fixture,
	isl_fixture_plain_callback callback);

/* A user pointer placed before its callback is not paired with it. */
__isl_export isl_stat isl_fixture_foreach_user_first(
	__isl_keep isl_fixture *fixture, void *user,
	isl_fixture_callback callback);

/* Two callbacks, each followed by its own user pointer. */
__isl_export isl_stat isl_fixture_foreach_pair(__isl_keep isl_fixture *fixture,
	isl_bool (*test)(__isl_keep isl_fixture *value, void *user),
	void *test_user, isl_fixture_callback callback, void *user);

/* A distinct callback type with the same C signature shares a trampoline. */
typedef isl_stat (*isl_fixture_other_callback)(__isl_keep isl_empty *value,
	void *user);
__isl_export isl_stat isl_fixture_foreach_empty(__isl_keep isl_fixture *fixture,
	isl_fixture_other_callback callback, void *user);

/* A callback returning an object takes its argument and gives its result. */
__isl_export __isl_give isl_fixture *isl_fixture_map(
	__isl_take isl_fixture *fixture,
	__isl_give isl_fixture *(*fn)(__isl_take isl_fixture *value, void *user),
	void *user);

/* Corner cases of the raw mapping. */

/* Integers narrower than int are not widened implicitly. */
__isl_export int isl_fixture_set_char(__isl_keep isl_fixture *fixture, char c);

/* An owned C string must be freed after decoding. */
__isl_export __isl_give char *isl_fixture_describe(
	__isl_keep isl_fixture *fixture);

/* A void pointer that is not a callback's user pointer stays visible. */
__isl_export __isl_give isl_fixture *isl_fixture_set_data(
	__isl_take isl_fixture *fixture, void *data);

isl_ctx *isl_ctx_alloc(void);
void isl_ctx_free(isl_ctx *ctx);

#endif
