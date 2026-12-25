// The kernel side of the index's watcher, in the eBPF DSL: the hooks on the VFS that see entries made, removed and
// moved, and the record each sends. Its emitter (prism.probe.EmitKt) writes the C, which the index compiles.
plugins {
	id("prime.kotlin-jvm")
}

dependencies {
	api("dev.primelibs:ebpf")
}

dependencies {
	testImplementation(testFixtures("dev.primelibs:ebpf"))
}
