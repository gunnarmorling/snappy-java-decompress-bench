FROM quay.io/fedora/fedora-minimal:45
RUN microdnf install -y gcc-c++ clang make curl git tar gzip binutils glibc-devel \
    findutils which && microdnf clean all
