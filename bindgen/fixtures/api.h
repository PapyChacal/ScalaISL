#ifndef BINDGEN_FIXTURE_API_H
#define BINDGEN_FIXTURE_API_H

typedef struct isl_fixture isl_fixture;
typedef struct isl_empty isl_empty;
typedef struct isl_shape isl_shape;

/* A piece is usable as a part, and a part as a fixture, like a point, a basic set and a set.
 * A part is also usable as a layer, declared second, like an affine expression as a piecewise one.
 */
struct __isl_subclass(isl_part) isl_piece;
struct __isl_subclass(isl_fixture) __isl_subclass(isl_layer) isl_part;
typedef struct isl_part isl_part;
typedef struct isl_layer isl_layer;
typedef struct isl_piece isl_piece;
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
	isl_fixture_mode_second = 2,
	isl_fixture_mode_default = isl_fixture_mode_first
};

enum isl_fixture_kind {
	isl_fixture_kind_error = -1,
	isl_fixture_kind_first = 0,
	isl_fixture_kind_second = 1
};

/* Value names omit the _type suffix of the enum name. */
enum isl_fixture_shape_type {
	isl_fixture_shape_round = 0,
	isl_fixture_shape_square = 1
};

/** A callback invoked for every fixture value. */
typedef isl_stat (*isl_fixture_callback)(__isl_keep isl_fixture *value, void *user);

/** Construct a fixture from a textual description. */
__isl_constructor __isl_give isl_fixture *isl_fixture_read_from_str(
	__isl_keep isl_ctx *ctx, const char *text);

/** Construct an empty fixture: a constructor whose only argument is the context. */
__isl_give isl_fixture *isl_fixture_alloc(isl_ctx *ctx);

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

__isl_give isl_part *isl_part_copy(__isl_keep isl_part *part);
__isl_null isl_part *isl_part_free(__isl_take isl_part *part);
isl_ctx *isl_part_get_ctx(__isl_keep isl_part *part);
__isl_give isl_piece *isl_piece_copy(__isl_keep isl_piece *piece);
__isl_null isl_piece *isl_piece_free(__isl_take isl_piece *piece);
isl_ctx *isl_piece_get_ctx(__isl_keep isl_piece *piece);
/* The two native conversion forms: a constructor of the supertype, and a method of the subtype. */
__isl_constructor
__isl_give isl_fixture *isl_fixture_from_part(__isl_take isl_part *part);
__isl_export
__isl_give isl_part *isl_piece_to_part(__isl_take isl_piece *piece);
/* A fixture argument also accepts a part or a piece. */
__isl_export
__isl_give isl_fixture *isl_fixture_union(__isl_take isl_fixture *fixture1,
	__isl_take isl_fixture *fixture2);
__isl_give isl_layer *isl_layer_copy(__isl_keep isl_layer *layer);
__isl_null isl_layer *isl_layer_free(__isl_take isl_layer *layer);
isl_ctx *isl_layer_get_ctx(__isl_keep isl_layer *layer);
__isl_constructor
__isl_give isl_layer *isl_layer_from_part(__isl_take isl_part *part);
/* Supertype methods offered by parts and pieces. */
int isl_layer_get_thickness(__isl_keep isl_layer *layer);
/* The same signature on both supertypes of a part: the first declared, fixture, wins. */
__isl_give isl_fixture *isl_fixture_normalize(__isl_take isl_fixture *fixture);
__isl_give isl_layer *isl_layer_normalize(__isl_take isl_layer *layer);
/* A part's own method takes precedence over its supertype's, for pieces too. */
__isl_give isl_part *isl_part_simplify(__isl_take isl_part *part);
__isl_give isl_fixture *isl_fixture_simplify(__isl_take isl_fixture *fixture);

/* A two-level subclass hierarchy, shaped like isl_ast_expr and isl_ast_expr_op. */
enum isl_shape_type {
	isl_shape_error = -1,
	isl_shape_round = 0,
	isl_shape_poly = 1
};

enum isl_shape_poly_type {
	isl_shape_poly_error = -1,
	isl_shape_poly_triangle = 3,
	isl_shape_poly_square = 4
};

__isl_give isl_shape *isl_shape_copy(__isl_keep isl_shape *shape);
__isl_null isl_shape *isl_shape_free(__isl_take isl_shape *shape);
isl_ctx *isl_shape_get_ctx(__isl_keep isl_shape *shape);
__isl_subclass(isl_shape)
enum isl_shape_type isl_shape_get_type(__isl_keep isl_shape *shape);
__isl_subclass(isl_shape_poly)
enum isl_shape_poly_type isl_shape_poly_get_type(__isl_keep isl_shape *shape);
/* A method of every shape. */
__isl_export __isl_give char *isl_shape_to_str(__isl_keep isl_shape *shape);
/* Subclass methods and their older, unexported forms on the base class. */
__isl_export int isl_shape_round_get_radius(__isl_keep isl_shape *shape);
int isl_shape_get_radius(__isl_keep isl_shape *shape);
__isl_export isl_size isl_shape_poly_get_n_side(__isl_keep isl_shape *shape);
isl_size isl_shape_get_poly_n_side(__isl_keep isl_shape *shape);
/* An exported base method sharing a subclass method's name is kept. */
__isl_export int isl_shape_get_area(__isl_keep isl_shape *shape);
__isl_export int isl_shape_poly_get_area(__isl_keep isl_shape *shape);
/* A subclass constructor. */
__isl_constructor
__isl_give isl_shape *isl_shape_round_from_radius(isl_ctx *ctx, int radius);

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

/* Callback argument ownership, read from the annotations inside the function-pointer type. */
/* Taken: the closure owns ISL's reference. */
__isl_export isl_stat isl_fixture_foreach_taken(__isl_keep isl_fixture *fixture,
	isl_stat (*fn)(__isl_take isl_fixture *value, void *user), void *user);
/* Unannotated: copied, like a kept argument, and reported. */
__isl_export isl_stat isl_fixture_foreach_unannotated(__isl_keep isl_fixture *fixture,
	isl_stat (*fn)(isl_fixture *value, void *user), void *user);
/* Taken without a copy function: borrowed, and handed back to ISL, like the printer of print_for. */
__isl_export __isl_give isl_empty *isl_fixture_pass_empty(__isl_keep isl_fixture *fixture,
	__isl_give isl_empty *(*fn)(__isl_take isl_empty *value, void *user), void *user);

/* A list, shaped like ISL's list template: its class is an IndexedSeq of fixtures. */
typedef struct isl_fixture_list isl_fixture_list;
__isl_export __isl_give isl_fixture_list *isl_fixture_list_copy(__isl_keep isl_fixture_list *list);
__isl_export void isl_fixture_list_free(__isl_take isl_fixture_list *list);
__isl_export isl_ctx *isl_fixture_list_get_ctx(__isl_keep isl_fixture_list *list);
__isl_export __isl_give isl_fixture_list *isl_fixture_list_alloc(isl_ctx *ctx, int n);
__isl_export __isl_give isl_fixture_list *isl_fixture_list_add(__isl_take isl_fixture_list *list,
	__isl_take isl_fixture *el);
__isl_export isl_size isl_fixture_list_size(__isl_keep isl_fixture_list *list);
__isl_export __isl_give isl_fixture *isl_fixture_list_get_at(__isl_keep isl_fixture_list *list, int index);
__isl_export __isl_give isl_fixture_list *isl_fixture_list_reverse(__isl_take isl_fixture_list *list);
/* Replaced by the IndexedSeq methods. */
__isl_export isl_stat isl_fixture_list_foreach(__isl_keep isl_fixture_list *list,
	isl_stat (*fn)(__isl_take isl_fixture *el, void *user), void *user);
__isl_export __isl_give isl_fixture_list *isl_fixture_list_map(__isl_take isl_fixture_list *list,
	__isl_give isl_fixture *(*fn)(__isl_take isl_fixture *el, void *user), void *user);
__isl_export isl_bool isl_fixture_list_every(__isl_keep isl_fixture_list *list,
	isl_bool (*test)(__isl_keep isl_fixture *el, void *user), void *user);
/* Takes a list. */
__isl_export __isl_give isl_fixture *isl_fixture_list_union(__isl_take isl_fixture_list *list);

/* Every list function but not named isl_*_list: not a list. */
typedef struct isl_bag isl_bag;
__isl_export __isl_give isl_bag *isl_bag_copy(__isl_keep isl_bag *bag);
__isl_export void isl_bag_free(__isl_take isl_bag *bag);
__isl_export isl_ctx *isl_bag_get_ctx(__isl_keep isl_bag *bag);
__isl_export __isl_give isl_bag *isl_bag_alloc(isl_ctx *ctx, int n);
__isl_export __isl_give isl_bag *isl_bag_add(__isl_take isl_bag *bag, __isl_take isl_fixture *el);
__isl_export isl_size isl_bag_size(__isl_keep isl_bag *bag);
__isl_export __isl_give isl_fixture *isl_bag_get_at(__isl_keep isl_bag *bag, int index);

/* Named isl_*_list but without an allocator and an add: an ordinary class. */
typedef struct isl_layer_list isl_layer_list;
__isl_export __isl_give isl_layer_list *isl_layer_list_copy(__isl_keep isl_layer_list *list);
__isl_export void isl_layer_list_free(__isl_take isl_layer_list *list);
__isl_export isl_ctx *isl_layer_list_get_ctx(__isl_keep isl_layer_list *list);
__isl_export isl_size isl_layer_list_size(__isl_keep isl_layer_list *list);
__isl_export __isl_give isl_layer *isl_layer_list_get_at(__isl_keep isl_layer_list *list, int index);

/* Identifiers: the user pointer carries a Scala value, freed through the free function. */
typedef struct isl_id isl_id;
__isl_export __isl_give isl_id *isl_id_copy(__isl_keep isl_id *id);
__isl_export void isl_id_free(__isl_take isl_id *id);
__isl_export isl_ctx *isl_id_get_ctx(__isl_keep isl_id *id);
__isl_export __isl_give isl_id *isl_id_alloc(isl_ctx *ctx, __isl_keep const char *name, void *user);
__isl_export void *isl_id_get_user(__isl_keep isl_id *id);
__isl_export __isl_give isl_id *isl_id_set_free_user(__isl_take isl_id *id,
	void (*free_user)(void *user));
__isl_export void (*isl_id_get_free_user(__isl_keep isl_id *id))(void *user);

/* Corner cases of the raw mapping. */

/* long follows the ABI, while long long stays 64 bits. */
__isl_export long isl_fixture_shift(__isl_keep isl_fixture *fixture, long offset, long long count);
__isl_export unsigned long isl_fixture_limit(__isl_keep isl_fixture *fixture);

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
